package dev.expertpvp.test.mixin;

import dev.expertpvp.test.ReplayP0KeepAliveBridge;
import dev.expertpvp.test.ReplayP0Probe;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.util.Util;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerCommonPacketListenerImpl.class)
public abstract class ReplayP0KeepAliveMixin implements ReplayP0KeepAliveBridge {
    @Shadow @Final protected MinecraftServer server;
    @Shadow @Final protected Connection connection;
    @Shadow private long keepAliveTime;
    @Shadow private boolean keepAlivePending;
    @Shadow private long keepAliveChallenge;

    @Override public void expertpvp$testChallenge(long challenge) {
        if (!Boolean.getBoolean("expertpvp.replayP0") || !server.isSingleplayer() || !server.isSameThread())
            throw new IllegalStateException("P0 challenge is restricted to the controlled integrated server thread");
        if (keepAlivePending) throw new IllegalStateException("Previous keepalive challenge was not acknowledged");
        keepAliveTime = Util.getMillis();
        keepAlivePending = true;
        keepAliveChallenge = challenge;
        connection.send(new ClientboundKeepAlivePacket(challenge));
    }

    @Inject(method = "handleKeepAlive", at = @At("RETURN"))
    private void expertpvp$keepaliveAccepted(ServerboundKeepAlivePacket packet, CallbackInfo ci) {
        if (packet.getId() == keepAliveChallenge && !keepAlivePending) ReplayP0Probe.applied("keepaliveAccepted");
    }
}
