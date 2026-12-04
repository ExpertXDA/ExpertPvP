package dev.expertpvp.test.mixin;

import dev.expertpvp.test.ReplayP4KeepAliveBridge;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.util.Util;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** P4 fixture capability only. No packet interception/cancellation or production source changes. */
@Mixin(ServerCommonPacketListenerImpl.class)
public abstract class ReplayP4KeepAliveMixin implements ReplayP4KeepAliveBridge {
    @Shadow @Final protected MinecraftServer server;
    @Shadow @Final protected Connection connection;
    @Shadow private long keepAliveTime;
    @Shadow private boolean keepAlivePending;
    @Shadow private long keepAliveChallenge;

    @Override public boolean expertpvp$p4Challenge(long challenge){
        if(!Boolean.getBoolean("expertpvp.replayP4Player")||System.getProperty("fabric.client.gametest")==null||!server.isSingleplayer()||!server.isSameThread())
            throw new IllegalStateException("P4 challenge requires its controlled integrated GameTest server owner");
        if(keepAlivePending)return false;
        keepAliveTime=Util.getMillis();keepAlivePending=true;keepAliveChallenge=challenge;
        connection.send(new ClientboundKeepAlivePacket(challenge));return true;
    }
}
