package moe.yui.morph.client

import com.mojang.blaze3d.platform.InputConstants
import moe.yui.morph.client.arm.FirstPersonArm
import moe.yui.morph.client.compat.openScreen
import moe.yui.morph.client.compat.overlayMessage
import moe.yui.morph.client.compat.registerKeyMapping
import moe.yui.morph.client.compat.registerPlayPayload
import moe.yui.morph.client.storage.ClientSettings
import moe.yui.morph.client.storage.ClientStorage
import moe.yui.morph.client.ui.ActionWheelScreen
import moe.yui.morph.client.ui.MorphScreen
import moe.yui.morph.client.ui.PreviewController
import moe.yui.morph.client.ui.PreviewEntities
import moe.yui.morph.client.ui.SkinCache
import moe.yui.morph.client.net.MorphPayload
import moe.yui.morph.protocol.C2SHello
import moe.yui.morph.protocol.C2SUnmorph
import moe.yui.morph.protocol.PacketCodec
import moe.yui.morph.protocol.Protocol
import moe.yui.morph.protocol.ProtocolException
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import org.slf4j.LoggerFactory

object YuiMorphClient : ClientModInitializer {
    private val logger = LoggerFactory.getLogger("YuiMorph")

    private val category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("yuimorph", "main"))
    private lateinit var openMenu: KeyMapping
    private lateinit var openActions: KeyMapping
    private lateinit var unmorph: KeyMapping

    override fun onInitializeClient() {
        ClientSettings.load()
        registerNetworking()
        registerKeys()
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("yuimorph", "status"), StatusHud)
        ClientTickEvents.END_CLIENT_TICK.register(::onTick)
        logger.info("YuiMorph 客户端已加载（协议版本 {}）", Protocol.VERSION)
    }

    private fun registerNetworking() {
        registerPlayPayload(MorphPayload.TYPE, MorphPayload.CODEC)

        ClientPlayNetworking.registerGlobalReceiver(MorphPayload.TYPE) { payload, _ ->
            try {
                MorphClientState.handle(PacketCodec.decodeS2C(payload.data))
            } catch (e: ProtocolException) {
                logger.warn("无法解析服务器发来的 YuiMorph 数据：{}", e.message)
            }
        }

        // 进服后握手；服务器没装 YuiMorph 时不会回复，客户端保持原版行为
        ClientPlayConnectionEvents.JOIN.register { _, _, _ ->
            MorphClientState.reset()
            ClientStorage.load()
            val version = FabricLoader.getInstance().getModContainer("yuimorph").map { it.metadata.version.friendlyString }.orElse("?")
            MorphClientState.send(C2SHello(Protocol.VERSION, version))
        }
        ClientPlayConnectionEvents.DISCONNECT.register { _, _ ->
            MorphClientState.reset()
            FirstPersonArm.clear()
            PreviewController.clear()
            PreviewEntities.clear()
            SkinCache.clear()
        }
    }

    private fun registerKeys() {
        // 不带类型的构造函数就是键盘按键（类型常量在 26.3 改过名）
        openMenu = registerKeyMapping(KeyMapping("key.yuimorph.open_menu", InputConstants.KEY_N, category))
        openActions = registerKeyMapping(KeyMapping("key.yuimorph.actions", InputConstants.KEY_G, category))
        unmorph = registerKeyMapping(KeyMapping("key.yuimorph.unmorph", InputConstants.KEY_DOWN, category))
    }

    /** 预览实体引用了创建时的世界，换世界（重生、跨维度）后要重建。 */
    private var lastLevel: Any? = null

    private fun onTick(mc: Minecraft) {
        ProxyTicker.tick(mc)
        if (mc.level !== lastLevel) {
            lastLevel = mc.level
            PreviewEntities.clear()
        }

        while (openMenu.consumeClick()) ifAccepted(mc) { mc.openScreen(MorphScreen()) }
        while (openActions.consumeClick()) ifAccepted(mc) {
            when {
                MorphClientState.self.disguiseId == null -> mc.player?.overlayMessage(Component.translatable("yuimorph.message.not_disguised"))
                MorphClientState.self.actions.isEmpty() -> mc.player?.overlayMessage(Component.translatable("yuimorph.screen.actions.empty"))
                else -> mc.openScreen(ActionWheelScreen(openActions))
            }
        }
        while (unmorph.consumeClick()) ifAccepted(mc) {
            if (MorphClientState.self.disguiseId != null) MorphClientState.send(C2SUnmorph)
        }
    }

    private inline fun ifAccepted(mc: Minecraft, block: () -> Unit) {
        if (MorphClientState.accepted) block()
        else mc.player?.overlayMessage(Component.translatable("yuimorph.message.server_unsupported"))
    }
}
