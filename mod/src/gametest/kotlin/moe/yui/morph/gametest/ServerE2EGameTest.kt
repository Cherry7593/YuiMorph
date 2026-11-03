package moe.yui.morph.gametest

import moe.yui.morph.client.MorphClientState
import moe.yui.morph.client.ui.PreviewController
import moe.yui.morph.protocol.C2SMorph
import moe.yui.morph.protocol.C2SUnmorph
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import net.minecraft.client.CameraType
import net.minecraft.client.gui.screens.ConnectScreen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.client.multiplayer.resolver.ServerAddress
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.animal.sheep.Sheep
import net.minecraft.world.item.DyeColor
import org.slf4j.LoggerFactory

/**
 * 连真实服务器的端到端测试：`./gradlew :mod:1.21.11:runClientGameTest -Pyuimorph.e2e=localhost:25570`。
 * 不带这个参数时跳过（其他 gametest 照常跑）。
 *
 * 服务器要装 YuiMorph 插件、离线模式；客户端用户名是开发环境默认的 Player0，需要 OP（伪装任意生物）、不能开白名单。
 * 服务器是 26.3、客户端是其他版本时，中间经过 ViaVersion / ViaBackwards，用来验证：
 * - 握手（插件消息）能通过 Via
 * - 预览：羊毛颜色在 1.21.11 上索引不同（26.1 给可成长生物加了一个字段），Via 必须知道预览实体的类型才能转换对
 * - 预览：客户端版本没有的生物（26.2 的 sulfur_cube）显示成 Via 替换的生物
 * - 代理实体：变身后第三人称看到的是对应颜色的羊
 */
class ServerE2EGameTest : FabricClientGameTest {
    private val logger = LoggerFactory.getLogger("YuiMorph-E2E")

    override fun runTest(context: ClientGameTestContext) {
        val address = System.getProperty("yuimorph.e2e") ?: return
        logger.info("连接 {}", address)
        context.runOnClient<RuntimeException> { mc ->
            ConnectScreen.startConnecting(TitleScreen(), mc, ServerAddress.parseString(address), ServerData("e2e", address, ServerData.Type.OTHER), false, null)
        }
        context.waitFor({ mc -> mc.player != null && mc.level != null }, 1200)
        context.waitFor({ MorphClientState.accepted }, 400)
        context.waitFor({ MorphClientState.available.isNotEmpty() }, 200)
        context.waitTicks(40)
        logger.info("握手成功，可用伪装 {} 个", context.computeOnClient<Int, RuntimeException> { MorphClientState.available.size })

        // 预览：红色的羊
        context.runOnClient<RuntimeException> { PreviewController.select("minecraft:sheep", mapOf("color" to "red")) }
        context.waitFor({ (PreviewController.entity as? Sheep)?.color == DyeColor.RED }, 100)
        logger.info("预览红羊：通过")

        // 预览：26.2 新增的生物，旧客户端上没有
        val cube = Identifier.parse("minecraft:sulfur_cube")
        val clientHasCube = context.computeOnClient<Boolean, RuntimeException> { BuiltInRegistries.ENTITY_TYPE.containsKey(cube) }
        if (context.computeOnClient<Boolean, RuntimeException> { MorphClientState.available.contains(cube.toString()) }) {
            context.runOnClient<RuntimeException> { PreviewController.select(cube.toString(), null) }
            context.waitFor({ PreviewController.entity != null }, 100)
            val type = context.computeOnClient<String, RuntimeException> { typeOf(PreviewController.entity) }
            logger.info("预览 sulfur_cube：客户端{}这种生物，预览实体是 {}", if (clientHasCube) "有" else "没有", type)
            if (clientHasCube) check(type == cube.toString()) { "预览实体应该是 sulfur_cube，实际 $type" }
            else check(type != "null") { "客户端没有 sulfur_cube 时应该按生成包显示替换的生物" }
        }
        context.runOnClient<RuntimeException> { PreviewController.clear() }

        // 代理实体：变身成红羊，第三人称看自己
        context.runOnClient<RuntimeException> { MorphClientState.send(C2SMorph("minecraft:sheep", mapOf("color" to "red"))) }
        context.waitFor({ (MorphClientState.proxy() as? Sheep)?.color == DyeColor.RED }, 200)
        logger.info("代理实体红羊：通过")
        context.runOnClient<RuntimeException> { mc -> mc.options.cameraType = CameraType.THIRD_PERSON_BACK }
        context.waitTicks(20)
        context.takeScreenshot("e2e-proxy-sheep")

        context.runOnClient<RuntimeException> { mc ->
            mc.options.cameraType = CameraType.FIRST_PERSON
            MorphClientState.send(C2SUnmorph)
        }
        context.waitFor({ MorphClientState.self.disguiseId == null }, 100)
        context.runOnClient<RuntimeException> { mc -> mc.disconnect(TitleScreen(), false) }
        context.waitForScreen(TitleScreen::class.java)
        logger.info("端到端测试全部通过")
    }

    private fun typeOf(entity: Entity?): String = entity?.let { BuiltInRegistries.ENTITY_TYPE.getKey(it.type).toString() } ?: "null"
}
