package moe.yui.morph.client.arm

import com.mojang.blaze3d.vertex.PoseStack
import moe.yui.morph.client.MorphClientState
import moe.yui.morph.client.storage.ClientSettings
import net.minecraft.client.DeltaTracker
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.entity.player.AvatarRenderer
import net.minecraft.client.renderer.entity.state.AvatarRenderState
import net.minecraft.client.renderer.entity.state.EntityRenderState
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.HumanoidArm
import org.slf4j.LoggerFactory
//? if >=26.3 {
import net.minecraft.client.renderer.state.level.PlayerRenderState
//?}

/**
 * 第一人称伪装手臂。设计见 docs/FIRST_PERSON_ARM.md。
 *
 * - 提取（[extract]）：取代理实体的 render state
 *   - 26.3：在 `LevelExtractor#extractPlayerState` 之后，挂到本地玩家的 `PlayerRenderState` 上
 *   - 之前的版本：没有第一人称的提取阶段，在画手之前（`ItemInHandRenderer` 开头）提取一次，两只手共用
 * - 提交（[render]）：原版要画玩家手的地方（空主手、拿地图）换成伪装的手
 *   - 玩家伪装：伪装的 AvatarRenderer + 伪装皮肤（粗 / 细手臂自动选）
 *   - 生物伪装：[MobArm]
 */
object FirstPersonArm {
    private val logger = LoggerFactory.getLogger("YuiMorph")

    /** 测试用：代替代理实体作为手臂来源。 */
    @JvmStatic
    var sourceOverride: Entity? = null

    /** 画手臂出过错的生物，之后当作没有手臂（避免每帧刷错误）。 */
    private val broken = HashSet<EntityType<*>>()

    //? if >=26.3 {
    @JvmStatic
    fun extract(state: PlayerRenderState, deltaTracker: DeltaTracker) {
        val holder = state as ProxyStateHolder
        holder.yuimorph_setProxyState(if (state.hasPlayer) extractProxy(deltaTracker) else null)
    }

    /** 由 Mixin 调用。返回 true 表示已经处理（画了伪装的手，或者按设置不画），false 表示照常画玩家的手。 */
    @JvmStatic
    fun render(playerState: PlayerRenderState, arm: HumanoidArm, poseStack: PoseStack, collector: SubmitNodeCollector, light: Int): Boolean =
        submit((playerState as ProxyStateHolder).yuimorph_getProxyState(), arm, poseStack, collector, light)
    //?} else {
    /*// 本帧代理实体的 render state
    private var current: EntityRenderState? = null

    @JvmStatic
    fun extract(deltaTracker: DeltaTracker) {
        current = extractProxy(deltaTracker)
    }

    // 由 Mixin 调用。返回 true 表示已经处理（画了伪装的手，或者按设置不画），false 表示照常画玩家的手
    @JvmStatic
    fun render(arm: HumanoidArm, poseStack: PoseStack, collector: SubmitNodeCollector, light: Int): Boolean =
        submit(current, arm, poseStack, collector, light)
    *///?}

    private fun extractProxy(deltaTracker: DeltaTracker): EntityRenderState? {
        if (!ClientSettings.firstPersonArm) return null
        val mc = Minecraft.getInstance()
        if (!mc.options.cameraType.isFirstPerson) return null
        val level = mc.level ?: return null
        val source = sourceOverride ?: MorphClientState.proxy() ?: return null
        if (source.isRemoved) return null
        val partialTick = deltaTracker.getGameTimeDeltaPartialTick(!level.tickRateManager().isEntityFrozen(source))
        return mc.entityRenderDispatcher.extractEntity(source, partialTick)
    }

    private fun submit(state: EntityRenderState?, arm: HumanoidArm, poseStack: PoseStack, collector: SubmitNodeCollector, light: Int): Boolean {
        state ?: return false

        if (state is AvatarRenderState) {
            val renderer = Minecraft.getInstance().entityRenderDispatcher.getRenderer(state) as AvatarRenderer<*>
            val skin = state.skin.body().texturePath()
            if (arm == HumanoidArm.RIGHT) renderer.renderRightHand(poseStack, collector, light, skin, state.showRightSleeve)
            else renderer.renderLeftHand(poseStack, collector, light, skin, state.showLeftSleeve)
            return true
        }

        val type = state.entityType
        if (type !in broken) {
            try {
                if (MobArm.submit(state, arm, poseStack, collector)) return true
            } catch (e: Exception) {
                broken += type
                logger.warn("无法画 {} 的第一人称手臂，之后不再尝试", EntityType.getKey(type), e)
            }
        }
        return ClientSettings.noArmFallback == ClientSettings.NoArmFallback.HIDE
    }

    fun clear() {
        MobArm.clear()
        //? if <26.3 {
        /*current = null
        *///?}
    }
}
