package moe.yui.morph.client.mixin;

import moe.yui.morph.client.ui.PreviewController;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 服务器把预览外观作为普通的生成包 + 实体元数据包发到「预览实体 ID」上。
 * 这个实体只存在于界面里，不能真的生成进世界，所以在这里接住，交给 PreviewController。
 * 生成包只是为了让服务器上的 Via 知道实体类型（见 PreviewController）。
 */
@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin {
    @Inject(method = "handleAddEntity", at = @At("HEAD"), cancellable = true)
    private void yuimorph$previewSpawn(ClientboundAddEntityPacket packet, CallbackInfo ci) {
        if (PreviewController.handleSpawn(packet.getId(), packet.getType())) ci.cancel();
    }

    @Inject(method = "handleSetEntityData", at = @At("HEAD"), cancellable = true)
    private void yuimorph$previewMetadata(ClientboundSetEntityDataPacket packet, CallbackInfo ci) {
        if (PreviewController.handleMetadata(packet.id(), packet.packedItems())) ci.cancel();
    }
}
