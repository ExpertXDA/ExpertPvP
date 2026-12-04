package dev.expertpvp.test.mixin;

import dev.expertpvp.test.ReplayP0Probe;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Connection.class)
public abstract class ReplayP0ConnectionMixin {
    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;Z)V", at = @At("HEAD"))
    private void expertpvp$observeSend(Packet<?> packet, ChannelFutureListener listener, boolean flush, CallbackInfo ci) {
        ReplayP0Probe.packet((Connection) (Object) this, packet, true);
    }

    @Inject(method = "channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;)V", at = @At("HEAD"))
    private void expertpvp$observeReceive(ChannelHandlerContext context, Packet<?> packet, CallbackInfo ci) {
        ReplayP0Probe.packet((Connection) (Object) this, packet, false);
    }
}
