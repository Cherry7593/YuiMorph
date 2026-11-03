package moe.yui.morph.client

import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import kotlin.math.abs

/**
 * 本人在乘坐（骑别人、被举起）时，代理实体也要按乘客渲染：坐姿、不摆腿、身体朝向跟着载具。
 *
 * 代理实体不会真正坐上载具（服务器发给本人的乘客包里只有本人，代理实体只是 [ProxyTicker] 每 tick
 * 复制本人位置），所以客户端认为它不是乘客，看起来就是「跟着走但站着」。这里不让它真的上车：
 * - 乘客数量会改变船、骆驼等的座位排布，本人会被挤到别的座位，镜头跟着偏
 * - 载具 tick 乘客时会把它挪到代理实体自己的乘坐点，和 [ProxyTicker] 复制的位置互相打架
 *
 * 而是在提取 render state 时照抄本人的乘坐状态。本人的位置本来就是乘坐位置，所以只需要改姿态。
 * 每帧读取本人当前状态，上车 / 下车 / 换世界 / 重生 / 代理实体重新生成都不需要额外同步。
 */
object ProxyRiding {
    /** [entity] 是代理实体并且本人正在乘坐时，返回本人的载具；否则返回 null。 */
    @JvmStatic
    fun vehicleOf(entity: Entity): Entity? {
        if (!MorphClientState.isProxy(entity)) return null
        return Minecraft.getInstance().player?.vehicle
    }

    /** 由 Mixin 在 LivingEntityRenderer#extractRenderState 之后调用，补上原版对乘客的处理。 */
    @JvmStatic
    fun adjust(entity: LivingEntity, state: LivingEntityRenderState, partialTicks: Float) {
        val vehicle = vehicleOf(entity) ?: return
        // 原版：乘客不播放走路动画
        state.walkAnimationPos = 0f
        state.walkAnimationSpeed = 0f
        if (vehicle !is LivingEntity) {
            state.wornHeadAnimationPos = 0f
            return
        }
        state.wornHeadAnimationPos = vehicle.walkAnimation.position(partialTicks)
        val headRot = Mth.rotLerp(partialTicks, entity.yHeadRotO, entity.yHeadRot)
        val vehicleBody = Mth.rotLerp(partialTicks, vehicle.yBodyRotO, vehicle.yBodyRot)
        state.bodyRot = RiderPose.bodyRot(headRot, vehicleBody)
        val yRot = RiderPose.wrapDegrees(headRot - state.bodyRot)
        state.yRot = if (state.isUpsideDown) -yRot else yRot
    }
}

/** 纯计算部分（不依赖游戏类，便于单元测试）。 */
object RiderPose {
    /** 原版 LivingEntityRenderer.solveBodyRot：骑在生物 / 玩家身上时，身体朝向以载具为基准，头最多偏 85°。 */
    fun bodyRot(headRot: Float, vehicleBodyRot: Float): Float {
        val headDiff = wrapDegrees(headRot - vehicleBodyRot).coerceIn(-85f, 85f)
        var bodyRot = headRot - headDiff
        if (abs(headDiff) > 50f) bodyRot += headDiff * 0.2f
        return bodyRot
    }

    /** 同 Mth.wrapDegrees(float)：结果在 [-180, 180)。 */
    fun wrapDegrees(degrees: Float): Float {
        var d = degrees % 360f
        if (d >= 180f) d -= 360f
        if (d < -180f) d += 360f
        return d
    }
}
