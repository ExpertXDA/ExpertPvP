package dev.expertpvp.test;

import io.netty.buffer.Unpooled;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.Attributes;
import java.util.EnumSet;
import java.util.List;

/** Platform-author test fixtures. Real native packets originate on the controlled integrated server connection. */
public final class ReplayP3ServerFixtures {
    private ReplayP3ServerFixtures(){}
    private static ServerPlayer recipient(MinecraftServer server){
        if(!server.isSameThread()||!server.isSingleplayer())throw new IllegalStateException("Controlled integrated server owner required");
        return server.getPlayerList().getPlayers().getFirst();
    }
    public static void latency(TestSingleplayerContext world,int milliseconds){
        if(milliseconds<0)throw new IllegalArgumentException("Negative fixture latency");
        world.getServer().runOnServer(server->{
            ServerPlayer player=recipient(server);
            // The public packet constructors obtain the listener's real latency and do not accept entries.
            // Its public native codec provides a bounded field-authored fixture without a private-field accessor.
            RegistryFriendlyByteBuf bytes=new RegistryFriendlyByteBuf(Unpooled.buffer(32),player.registryAccess());
            try{
                bytes.writeEnumSet(EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LATENCY),ClientboundPlayerInfoUpdatePacket.Action.class);
                bytes.writeVarInt(1);bytes.writeUUID(player.getUUID());bytes.writeVarInt(milliseconds);
                ClientboundPlayerInfoUpdatePacket packet=ClientboundPlayerInfoUpdatePacket.STREAM_CODEC.decode(bytes);
                if(bytes.isReadable())throw new AssertionError("Native latency fixture has trailing bytes");
                player.connection.send(packet);
            }finally{bytes.release();}
        });
    }
    public static void damageUnknown(TestSingleplayerContext world){
        world.getServer().runOnServer(server->{
            ServerPlayer player=recipient(server);
            // Generic DamageSource has no actor/direct entity; this packet contains no damage-amount field.
            player.connection.send(new ClientboundDamageEventPacket(player,player.damageSources().generic()));
        });
    }
    public static void health(TestSingleplayerContext world,float health,float absorption){
        if(!Float.isFinite(health)||health<0||!Float.isFinite(absorption)||absorption<0||absorption>1024)throw new IllegalArgumentException("Fixture health/absorption bounds");
        world.getServer().runOnServer(server->{
            ServerPlayer player=recipient(server);if(health>player.getMaxHealth())throw new IllegalArgumentException("Fixture health exceeds actual native maximum");
            var capacity=player.getAttribute(Attributes.MAX_ABSORPTION);if(capacity==null)throw new AssertionError("Native player lacks absorption attribute");
            if(capacity.getValue()<absorption)capacity.setBaseValue(absorption);
            player.setHealth(health);player.setAbsorptionAmount(absorption);
            player.connection.send(new ClientboundUpdateAttributesPacket(player.getId(),List.of(capacity)));
            var metadata=player.getEntityData().packDirty();if(metadata!=null&&!metadata.isEmpty())player.connection.send(new ClientboundSetEntityDataPacket(player.getId(),metadata));
            player.connection.send(new ClientboundSetHealthPacket(player.getHealth(),player.getFoodData().getFoodLevel(),player.getFoodData().getSaturationLevel()));
        });
    }
}
