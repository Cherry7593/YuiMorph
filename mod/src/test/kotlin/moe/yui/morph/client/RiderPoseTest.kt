package moe.yui.morph.client

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RiderPoseTest {
    private fun close(expected: Float, actual: Float) = assertEquals(expected, actual, 1e-4f)

    @Test
    fun `body follows vehicle when head is within range`() {
        // 头偏 30°：身体保持载具朝向
        close(90f, RiderPose.bodyRot(headRot = 120f, vehicleBodyRot = 90f))
        close(90f, RiderPose.bodyRot(headRot = 90f, vehicleBodyRot = 90f))
    }

    @Test
    fun `body turns slightly when head is turned far`() {
        // 头偏 60°（> 50°）：身体往头的方向多转 60 × 0.2 = 12°
        close(12f, RiderPose.bodyRot(headRot = 60f, vehicleBodyRot = 0f))
        close(-12f, RiderPose.bodyRot(headRot = -60f, vehicleBodyRot = 0f))
    }

    @Test
    fun `head offset is clamped to 85 degrees`() {
        // 头偏 120°：按 85° 算，身体 = 120 - 85 + 85 × 0.2 = 52
        close(52f, RiderPose.bodyRot(headRot = 120f, vehicleBodyRot = 0f))
    }

    @Test
    fun `wraps across the 180 degree seam`() {
        // 载具 170°，头 -170°（实际只差 20°）：身体仍是载具朝向（相差 360° 等价）
        close(170f - 360f, RiderPose.bodyRot(headRot = -170f, vehicleBodyRot = 170f))
    }

    @Test
    fun `wrapDegrees matches vanilla range`() {
        close(-180f, RiderPose.wrapDegrees(180f))
        close(179f, RiderPose.wrapDegrees(179f))
        close(-170f, RiderPose.wrapDegrees(190f))
        close(10f, RiderPose.wrapDegrees(-350f))
        close(0f, RiderPose.wrapDegrees(720f))
    }
}
