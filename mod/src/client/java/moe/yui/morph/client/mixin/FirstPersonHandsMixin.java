package moe.yui.morph.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import moe.yui.morph.client.arm.FirstPersonArm;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.HumanoidArm;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
//? if >=26.3 {
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.renderer.FirstPersonHandsAndItemsRenderer;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
//?} else {
/*import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ItemInHandRenderer;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
*///?}

/**
 * 第一人称的手（空主手、拿地图）最终都是 AvatarRenderer 的 renderRightHand / renderLeftHand，
 * 伪装中换成伪装的手臂；FirstPersonArm.render 返回 false 时照常画玩家自己的手。
 * <p>
 * 26.3：两条路径汇合到 FirstPersonHandsAndItemsRenderer#renderPlayerHand，代理实体已在提取阶段准备好（LevelExtractorMixin）。
 * 之前的版本：ItemInHandRenderer 的 renderPlayerArm（空手）和 renderMapHand（地图）各调用一次，
 * 没有第一人称的提取阶段，所以在画手之前提取一次代理实体。
 */
//? if >=26.3 {
@Mixin(FirstPersonHandsAndItemsRenderer.class)
public abstract class FirstPersonHandsMixin {
    @WrapOperation(method = "renderPlayerHand", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/player/AvatarRenderer;renderRightHand(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;Z)V"))
    private void yuimorph$rightHand(AvatarRenderer<?> renderer, PoseStack poseStack, SubmitNodeCollector collector, int light, Identifier skin, boolean sleeve,
                                    Operation<Void> original, @Local(argsOnly = true) PlayerRenderState playerState) {
        if (!FirstPersonArm.render(playerState, HumanoidArm.RIGHT, poseStack, collector, light)) {
            original.call(renderer, poseStack, collector, light, skin, sleeve);
        }
    }

    @WrapOperation(method = "renderPlayerHand", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/player/AvatarRenderer;renderLeftHand(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;Z)V"))
    private void yuimorph$leftHand(AvatarRenderer<?> renderer, PoseStack poseStack, SubmitNodeCollector collector, int light, Identifier skin, boolean sleeve,
                                   Operation<Void> original, @Local(argsOnly = true) PlayerRenderState playerState) {
        if (!FirstPersonArm.render(playerState, HumanoidArm.LEFT, poseStack, collector, light)) {
            original.call(renderer, poseStack, collector, light, skin, sleeve);
        }
    }
}
//?} else {
/*@Mixin(ItemInHandRenderer.class)
public abstract class FirstPersonHandsMixin {
    // 26.2 起叫 submitHandsWithItems，之前叫 renderHandsWithItems（只会命中其中一个）
    @Inject(method = {"renderHandsWithItems", "submitHandsWithItems"}, at = @At("HEAD"))
    private void yuimorph$extractProxy(CallbackInfo ci) {
        FirstPersonArm.extract(Minecraft.getInstance().getDeltaTracker());
    }

    @WrapOperation(method = {"renderPlayerArm", "renderMapHand"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/player/AvatarRenderer;renderRightHand(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;Z)V"))
    private void yuimorph$rightHand(AvatarRenderer<?> renderer, PoseStack poseStack, SubmitNodeCollector collector, int light, Identifier skin, boolean sleeve,
                                    Operation<Void> original) {
        if (!FirstPersonArm.render(HumanoidArm.RIGHT, poseStack, collector, light)) {
            original.call(renderer, poseStack, collector, light, skin, sleeve);
        }
    }

    @WrapOperation(method = {"renderPlayerArm", "renderMapHand"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/player/AvatarRenderer;renderLeftHand(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;Z)V"))
    private void yuimorph$leftHand(AvatarRenderer<?> renderer, PoseStack poseStack, SubmitNodeCollector collector, int light, Identifier skin, boolean sleeve,
                                   Operation<Void> original) {
        if (!FirstPersonArm.render(HumanoidArm.LEFT, poseStack, collector, light)) {
            original.call(renderer, poseStack, collector, light, skin, sleeve);
        }
    }
}
*///?}
