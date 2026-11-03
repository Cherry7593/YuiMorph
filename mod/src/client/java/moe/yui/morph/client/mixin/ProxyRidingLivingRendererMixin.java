package moe.yui.morph.client.mixin;

import moe.yui.morph.client.ProxyRiding;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 本人乘坐时，代理实体按乘客提取 render state（不摆腿、身体朝向跟着载具）。见 ProxyRiding。 */
@Mixin(LivingEntityRenderer.class)
public abstract class ProxyRidingLivingRendererMixin {
    @Inject(
            method = "extractRenderState(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;F)V",
            at = @At("TAIL")
    )
    private void yuimorph$proxyRiding(LivingEntity entity, LivingEntityRenderState state, float partialTicks, CallbackInfo ci) {
        ProxyRiding.adjust(entity, state, partialTicks);
    }
}
