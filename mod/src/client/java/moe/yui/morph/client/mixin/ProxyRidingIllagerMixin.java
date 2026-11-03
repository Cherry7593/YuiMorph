package moe.yui.morph.client.mixin;

import moe.yui.morph.client.ProxyRiding;
import net.minecraft.client.renderer.entity.IllagerRenderer;
import net.minecraft.client.renderer.entity.state.IllagerRenderState;
import net.minecraft.world.entity.monster.illager.AbstractIllager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 灾厄村民（掠夺者、卫道士、唤魔者、幻术师）的坐姿看 isRiding，不走人形模型。见 ProxyRiding。 */
@Mixin(IllagerRenderer.class)
public abstract class ProxyRidingIllagerMixin {
    @Inject(
            method = "extractRenderState(Lnet/minecraft/world/entity/monster/illager/AbstractIllager;Lnet/minecraft/client/renderer/entity/state/IllagerRenderState;F)V",
            at = @At("TAIL")
    )
    private void yuimorph$proxySits(AbstractIllager entity, IllagerRenderState state, float partialTicks, CallbackInfo ci) {
        if (ProxyRiding.vehicleOf(entity) != null) state.isRiding = true;
    }
}
