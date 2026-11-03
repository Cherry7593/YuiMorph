package moe.yui.morph.client.mixin;

import moe.yui.morph.client.ProxyRiding;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 人形模型的坐姿只看 render state 的 isPassenger（= entity.isPassenger()）。
 * 本人乘坐时让代理实体也坐下；玩家伪装（AvatarRenderer）同样走这个方法。
 * 灾厄村民另见 ProxyRidingIllagerMixin，其他生物原版就没有坐姿。见 ProxyRiding。
 */
@Mixin(HumanoidMobRenderer.class)
public abstract class ProxyRidingHumanoidMixin {
    @Inject(method = "extractHumanoidRenderState", at = @At("TAIL"))
    private static void yuimorph$proxySits(LivingEntity entity, HumanoidRenderState state, float partialTicks, ItemModelResolver itemModelResolver,
                                           CallbackInfo ci) {
        if (ProxyRiding.vehicleOf(entity) != null) state.isPassenger = true;
    }
}
