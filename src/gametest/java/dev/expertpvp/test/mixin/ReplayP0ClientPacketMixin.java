package dev.expertpvp.test.mixin;

import dev.expertpvp.test.ReplayP0Probe;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public abstract class ReplayP0ClientPacketMixin {
    @Inject(method = "handleSystemChat", at = @At("RETURN"))
    private void expertpvp$chatApplied(ClientboundSystemChatPacket packet, CallbackInfo ci) {
        if (packet.content().getString().startsWith("EXPERTPVP P0 CONTROLLED")) ReplayP0Probe.applied("controlledChat");
    }

    @Inject(method = "handleMovePlayer", at = @At("RETURN"))
    private void expertpvp$correctionApplied(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
        ReplayP0Probe.applied("correction");
    }
}
