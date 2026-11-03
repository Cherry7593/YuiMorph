# YuiMorph 开发计划

## 工程结构

```
YuiMorph/
├── protocol/   纯 Kotlin，客户端↔服务端协议定义与编解码（不依赖 MC）
├── plugin/     Folia 26.3 插件（Paper plugin，PacketEvents 渲染）
└── mod/        Fabric 客户端 Mod（可选增强），1.21.11 / 26.1.2 / 26.2 / 26.3 多版本
    ├── src/                共用源码（按 26.3 书写，Stonecutter 条件注释）
    └── versions/<版本>/     每个 MC 版本一个子项目 :mod:<版本>，只有 gradle.properties 和构建产物
```

- 包名：`moe.yui.morph`；Mod ID：`yuimorph`；插件消息频道：`yuimorph:main`
- 插件把 `protocol` 和 Kotlin 标准库打包进 jar（shadow，并重定位 Kotlin）；Mod 使用 fabric-language-kotlin，`protocol` 用 jar-in-jar 打包进去
- `./gradlew :plugin:deploy` 构建后把插件 jar 拷贝到测试服 `plugins/`

## 关键版本

| 依赖 | 版本 |
|---|---|
| Gradle | 9.8.1 |
| Kotlin | 2.4.21 |
| folia-api | 26.3.build.3-alpha |
| PacketEvents | 2.14.0（服务器作为前置插件安装） |
| Fabric Loader / Loom | 0.19.5 / 1.19.1（1.21.11 用 fabric-loom-remap + Mojang 映射，26.1+ 用 fabric-loom） |
| Fabric API | 0.141.6+1.21.11 / 0.155.3+26.1.2 / 0.161.0+26.2 / 0.163.0+26.3 |
| Stonecutter / loom-back-compat | 0.9.8 / 0.4.3 |
| fabric-language-kotlin | 1.14.2+kotlin.2.4.21 |

## 渲染方案（服务端）

和 LibsDisguises / FeatherMorph 一样，改写**发给其他玩家**的数据包，伪装实体沿用玩家的 entity id，因此移动、转头这类包不用处理就能生效：

- `SPAWN_ENTITY`（玩家）→ 取消，改发伪装实体的生成包、完整元数据和装备
- `ENTITY_METADATA` → 只保留 Entity / LivingEntity 公共字段，去掉玩家专属字段，再叠加伪装自己的属性
- 伪装成玩家时 → 先发假的 `PLAYER_INFO_UPDATE`（伪装名和皮肤，使用虚拟 UUID），再生成玩家实体
- 变身或取消时 → 对当前观察者先发 `DESTROY_ENTITIES`，再按新状态重新生成
- 只用 PacketEvents 和 Folia 调度 API，所有状态都放在线程安全的容器里，不在 Netty 线程里读写世界

## 多版本 Mod

- 构建：`settings.gradle.kts` 里 `stonecutter { create(":mod") { versions(...) } }`；`mod/build.gradle.kts` 是每个版本节点的构建脚本，`loom-back-compat` 按版本选 Loom 插件
- 代码：`mod/src` 按 26.3 写。纯改名 / 搬家（GuiGraphics → GuiGraphicsExtractor、EntityType → EntityTypes、`commonTick`、`PoseStack#rotate`、Fabric API 的注册方法……）集中在 `client/compat/Compat.kt`；思路不同的差异就地写条件注释
- 第一人称手臂：26.3 有单独的提取阶段（`LevelExtractor` + `PlayerRenderState`）；之前的版本在 `ItemInHandRenderer` 画手之前提取一次（`FirstPersonHandsMixin` 的另一分支）。`CapturingCollector` 用动态代理实现 `SubmitNodeCollector`，因为这个接口每个版本都不一样
- 只在部分版本存在的 Mixin 在 `mod/build.gradle.kts` 的 `versionMixins` 里补进 mixin 配置（JSON 不能写条件注释）
- Java 文件的条件分支里不要写 `/* */` 块注释（Java 不支持嵌套注释），用 `//`
- 加新 MC 版本：`settings.gradle.kts` 加版本、新建 `mod/versions/<版本>/gradle.properties`，编译报错处补条件，再跑 `:mod:<版本>:runClientGameTest`（Mixin 注入失败会直接报错）

## ViaVersion / ViaBackwards

服务器是 26.3，其他版本的客户端经 Via 进服。客户端 Mod 依赖的原版包都要经过 Via 转换：

- 插件消息（`yuimorph:main`）原样透传，协议本身与 MC 版本无关
- 代理实体：服务器发了生成包，Via 知道它的类型，元数据、装备都能正确转换；新生物会被换成 Via 的替代生物
- **预览实体**：以前只发元数据，Via 不知道实体类型，只做与类型无关的转换（字段增删、索引平移都跳过）。例如 26.1 给可成长生物加了 `AGE_LOCKED`，1.21.11 客户端收到的羊毛颜色落在不存在的索引 18 上（`ArrayIndexOutOfBoundsException`）。协议 3 起服务器先给预览实体发一个生成包（客户端拦下、不进世界），Via 才能按类型转换；客户端也按生成包里 Via 转换后的类型建预览
- 端到端测试 `ServerE2EGameTest`：`./gradlew :mod:<版本>:runClientGameTest -Pyuimorph.e2e=<地址>`，连一个装了 Via 的 26.3 服务器（离线模式、关白名单、`Player0` 有 OP），检查握手、红羊预览、新生物替换、代理实体

## 实体数据表

`entity-layouts.tsv`（元数据字段）和 `entity-traits.tsv`（尺寸、默认最大生命值）都在 `plugin/src/main/resources/`，由 `scripts/gen-entity-layouts.py` 从服务端 jar 的字节码生成。属性按字段名（例如 `Sheep.DATA_WOOL_ID`）查找索引，不写死数字。

**升级 MC 版本时必须重新生成**：

```bash
python3 scripts/gen-entity-layouts.py <服务端 jar>
./gradlew :plugin:test   # 包含“任何属性都不会发出越界索引”的全量检查
```

## 已知限制（M1）

- 没装客户端 Mod 的伪装者看不到自己的伪装（装了 Mod 后按 F5 可以看到）
- 脚步声沿用玩家的（由方块决定，和生物一致）；受击音效靠坐标匹配改写，极少数同一刻同一位置多人受伤时可能漏改
- 插件停用时只能尽力恢复玩家本体（Folia 停用阶段不能调度区域任务），失败时重新进入视野就会恢复

## 客户端兼容性经验

代理实体和玩家完全重叠，必须对本地物理和准星「不存在」。不要只拦入口，要拦动作本身：

- 很多生物重写 `isPushable` / `isPickable` / `canBeCollidedWith` 且不调用父类，在基类上打补丁会被绕过
- **EntityCulling** 会用自己的 `basicTick` tick 被剔除（不渲染）的实体，绕过 `ClientLevel#tickNonPassenger`
- **Lithium** 替换了实体查询，绕过 `Level#getEntities`

当前做法：代理实体的 `tick` / `aiStep` 只允许在 `ProxyTicker` 手动 tick 时运行；`pushEntities`、`push(Entity)`、`canCollideWith` 对代理实体一律无效。

乘坐：代理实体**不真正上车**（服务器发给本人的乘客包里只有本人）。如果让它上车，船、骆驼等会按乘客数量重排座位，本人会被挤到别的座位；载具 tick 乘客时还会把它挪到自己的乘坐点，和 `ProxyTicker` 复制的位置打架。所以本人乘坐时只在提取 render state 时照抄乘客状态（`ProxyRiding`：人形 `isPassenger`、灾厄村民 `isRiding`、不摆腿、身体朝向跟着载具），每帧读取本人状态，不依赖任何发包时机。

## 里程碑

| # | 内容 | 对应需求 |
|---|---|---|
| M0 ✅ | 多模块骨架，三个模块都能编译；插件能在测试服上加载 | — |
| M1 ✅ | 伪装成生物（发包渲染）、`/morph` `/unmorph`、权限、JSON 存储、击杀解锁 | A1 B1 C3/C4 |
| M2 ✅ | 伪装成玩家（皮肤）、伪装属性（变种 / 颜色 / 大小 / 名字） | A1 A3 |
| M3 ✅ | 箱子 GUI、交换请求、管理命令、封禁列表、语言文件 | B2 B5 C2 |
| M4 ✅ | 碰撞箱、血量缩放、环境音效、离线恢复、强制伪装 | A5 A6 A7 |
| M5 ✅ | 伪装动作 | A4 |
| M6 ✅ | 协议与 Fabric Mod：自身伪装渲染、选择界面、快捷键、HUD | G2 |
| M7 ✅ | 第一人称伪装手臂（设计见 [`FIRST_PERSON_ARM.md`](FIRST_PERSON_ARM.md)） | G2 |
| M8 🚧 | 怪物仇恨（设计见 [`MOB_AGGRO.md`](MOB_AGGRO.md)）：代码和单元测试完成，待实机验证 | A8 |
