package moe.yui.morph.client.compat

import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.chat.Component
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntitySpawnReason
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.Mannequin
import net.minecraft.world.level.Level
import org.joml.Quaternionfc

/*
 * 各 MC 版本之间纯粹的 API 改名 / 搬家集中在这里，其他代码只调用这些函数。
 * 条件注释由 Stonecutter 处理（见 settings.gradle.kts），mod/src 按 26.3 书写。
 * 需要不同实现思路的差异（例如第一人称手臂的挂载点）留在各自的文件里。
 */

// ---------------- 界面绘制：26.1 把 GuiGraphics 改成了 GuiGraphicsExtractor，参数不变 ----------------

//? if >=26.1 {
typealias Gfx = net.minecraft.client.gui.GuiGraphicsExtractor
//?} else {
/*typealias Gfx = net.minecraft.client.gui.GuiGraphics

fun Gfx.text(font: Font, text: String, x: Int, y: Int, color: Int) = drawString(font, text, x, y, color)
fun Gfx.text(font: Font, text: Component, x: Int, y: Int, color: Int) = drawString(font, text, x, y, color)
fun Gfx.text(font: Font, text: String, x: Int, y: Int, color: Int, shadow: Boolean) = drawString(font, text, x, y, color, shadow)
fun Gfx.text(font: Font, text: Component, x: Int, y: Int, color: Int, shadow: Boolean) = drawString(font, text, x, y, color, shadow)
fun Gfx.centeredText(font: Font, text: String, x: Int, y: Int, color: Int) = drawCenteredString(font, text, x, y, color)
fun Gfx.centeredText(font: Font, text: Component, x: Int, y: Int, color: Int) = drawCenteredString(font, text, x, y, color)
*///?}

/** 在矩形区域内画实体，模型转向 ([lookX], [lookY])。 */
fun drawEntity(g: Gfx, x0: Int, y0: Int, x1: Int, y1: Int, scale: Int, yOffset: Float, lookX: Float, lookY: Float, entity: LivingEntity) {
    //? if >=26.1 {
    InventoryScreen.extractEntityInInventoryFollowsMouse(g, x0, y0, x1, y1, scale, yOffset, lookX, lookY, entity)
    //?} else {
    /*InventoryScreen.renderEntityInInventoryFollowsMouse(g, x0, y0, x1, y1, scale, yOffset, lookX, lookY, entity)
    *///?}
}

/** 打开界面（26.2 起归 Gui 管）。 */
fun Minecraft.openScreen(screen: Screen?) {
    //? if >=26.2 {
    gui.setScreen(screen)
    //?} else {
    /*setScreen(screen)
    *///?}
}

/** 物品栏上方的提示文字。 */
fun LocalPlayer.overlayMessage(message: Component) {
    //? if >=26.1 {
    sendOverlayMessage(message)
    //?} else {
    /*displayClientMessage(message, true)
    *///?}
}

/** 第三人称（相机不在玩家眼睛里）。 */
fun Minecraft.isCameraDetached(): Boolean =
    //? if >=26.2 {
    gameRenderer.mainCamera().isDetached
    //?} else {
    /*gameRenderer.mainCamera.isDetached
    *///?}

// ---------------- 实体 ----------------

/**
 * 手动 tick 实体之前要做的事：记录旧位置、推进 tickCount（`ClientLevel#tickNonPassenger` 里 tick 之前的那几行）。
 * 26.3 把它们合并成了 `Entity#commonTick`。
 */
fun Entity.beforeManualTick() {
    //? if >=26.3 {
    commonTick()
    //?} else {
    /*setOldPosAndRot()
    tickCount++
    *///?}
}

/** 创建一个不进世界的实体，跳过生成检查（例如和平难度下的敌对生物）。 */
fun <T : Entity> EntityType<T>.createDetached(level: Level): T? =
    //? if >=26.2 {
    create(level, net.minecraft.world.entity.EntitySpawnRequest(EntitySpawnReason.LOAD, true))
    //?} else {
    /*create(level, EntitySpawnReason.LOAD) // 26.2 之前这里只检查特性开关，不检查难度
    *///?}

/** 26.2 把原版实体类型常量从 EntityType 挪到了 EntityTypes。 */
val MANNEQUIN: EntityType<Mannequin> =
    //? if >=26.2 {
    net.minecraft.world.entity.EntityTypes.MANNEQUIN
    //?} else {
    /*EntityType.MANNEQUIN
    *///?}

// ---------------- 渲染 ----------------

/** 26.3 把 `PoseStack#mulPose(Quaternion)` 改名为 `rotate`。 */
fun PoseStack.rotateBy(rotation: Quaternionfc) {
    //? if >=26.3 {
    rotate(rotation)
    //?} else {
    /*mulPose(rotation)
    *///?}
}

// ---------------- 注册 ----------------

fun registerKeyMapping(key: KeyMapping): KeyMapping =
    //? if >=26.1 {
    net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper.registerKeyMapping(key)
    //?} else {
    /*net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper.registerKeyBinding(key)
    *///?}

/** 双向的游戏阶段插件消息。 */
fun <T : CustomPacketPayload> registerPlayPayload(type: CustomPacketPayload.Type<T>, codec: StreamCodec<RegistryFriendlyByteBuf, T>) {
    //? if >=26.1 {
    net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry.clientboundPlay().register(type, codec)
    net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry.serverboundPlay().register(type, codec)
    //?} else {
    /*net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry.playS2C().register(type, codec)
    net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry.playC2S().register(type, codec)
    *///?}
}
