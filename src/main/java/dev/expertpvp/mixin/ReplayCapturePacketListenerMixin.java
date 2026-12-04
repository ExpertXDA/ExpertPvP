package dev.expertpvp.mixin;

import dev.expertpvp.replay.capture.platform.ClientCaptureHooks;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Read-only post-application observation. Packet processing, corrections and acknowledgements are untouched. */
@Mixin(ClientPacketListener.class)
public abstract class ReplayCapturePacketListenerMixin {
    @Inject(method={"handleBlockUpdate","handleChunkBlocksUpdate"},at=@At("HEAD"))
    private void expertpvp$serverBefore(CallbackInfo ci){ClientCaptureHooks.enterServerChange();}
    @Inject(method={"handleBlockUpdate","handleChunkBlocksUpdate"},at=@At("RETURN"))
    private void expertpvp$serverAfter(CallbackInfo ci){ClientCaptureHooks.exitServerChange();}
    @Inject(method="handleTeleportEntity",at=@At("RETURN"))
    private void expertpvp$teleported(ClientboundTeleportEntityPacket packet,CallbackInfo ci){ClientCaptureHooks.entityTeleported(packet.id());}
    @Inject(method="handleEntityPositionSync",at=@At("RETURN"))
    private void expertpvp$positionSynced(ClientboundEntityPositionSyncPacket packet,CallbackInfo ci){ClientCaptureHooks.entityTeleported(packet.id());}
    @Inject(method="handleMovePlayer",at=@At("RETURN"))
    private void expertpvp$selfCorrected(ClientboundPlayerPositionPacket packet,CallbackInfo ci){ClientCaptureHooks.localPlayerTeleported();}
}
