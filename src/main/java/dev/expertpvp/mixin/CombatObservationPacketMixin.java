package dev.expertpvp.mixin;

import dev.expertpvp.analytics.platform.CombatObservationHooks;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Passive RETURN observations, after vanilla applies packets on its client owner. No cancellation or injection. */
@Mixin(ClientPacketListener.class)
public abstract class CombatObservationPacketMixin {
    @Inject(method="handleDamageEvent",at=@At("RETURN"))
    private void expertpvp$damage(ClientboundDamageEventPacket packet,CallbackInfo ci){CombatObservationHooks.damage(packet);}
    @Inject(method="handleAnimate",at=@At("RETURN"))
    private void expertpvp$critical(ClientboundAnimatePacket packet,CallbackInfo ci){CombatObservationHooks.critical(packet);}
    @Inject(method="handleEntityEvent",at=@At("RETURN"))
    private void expertpvp$entityEvent(ClientboundEntityEventPacket packet,CallbackInfo ci){CombatObservationHooks.entityEvent(packet);}
    @Inject(method="handlePlayerInfoUpdate",at=@At("RETURN"))
    private void expertpvp$latency(ClientboundPlayerInfoUpdatePacket packet,CallbackInfo ci){CombatObservationHooks.latency(packet);}
    @Inject(method="handleTeleportEntity",at=@At("RETURN"))
    private void expertpvp$teleport(ClientboundTeleportEntityPacket packet,CallbackInfo ci){CombatObservationHooks.teleport(packet.id());}
    @Inject(method="handleEntityPositionSync",at=@At("RETURN"))
    private void expertpvp$positionSync(ClientboundEntityPositionSyncPacket packet,CallbackInfo ci){CombatObservationHooks.teleport(packet.id());}
    @Inject(method="handleMovePlayer",at=@At("RETURN"))
    private void expertpvp$ownCorrection(ClientboundPlayerPositionPacket packet,CallbackInfo ci){CombatObservationHooks.ownTeleport();}
}
