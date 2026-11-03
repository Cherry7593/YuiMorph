package moe.yui.morph.protocol

/** 协议常量。客户端版本不在 [MIN_VERSION]..[VERSION] 之间时，服务端拒绝启用客户端增强，玩家仍可正常游玩。 */
object Protocol {
    /** 插件消息频道（Bukkit / Fabric 两侧都用这个标识）。 */
    const val CHANNEL = "yuimorph:main"

    /**
     * 协议版本，任何包结构或交互方式变化都要 +1。
     *
     * - 3：预览元数据之前，服务器先给预览实体发一个原版生成包（客户端拦下，不进世界）。
     *   这样服务器装了 ViaVersion / ViaBackwards 时，Via 知道这个实体的类型，才能把元数据按类型转换成客户端版本的格式；
     *   客户端也按生成包里（Via 转换后）的实体类型创建预览，例如旧版本没有的生物会显示成 Via 替换的生物。
     */
    const val VERSION = 3

    /** 服务端仍然接受的最低客户端协议版本（2 = 0.4.0，只是不发预览生成包）。 */
    const val MIN_VERSION = 2

    /** 单个包的最大字节数，防止恶意客户端发送超大包。 */
    const val MAX_PACKET_BYTES = 1 shl 20
}
