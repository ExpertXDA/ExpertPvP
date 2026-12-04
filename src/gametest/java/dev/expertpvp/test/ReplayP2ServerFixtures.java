package dev.expertpvp.test;

import com.mojang.authlib.GameProfile;
import com.mojang.datafixers.util.Pair;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.*;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomModelData;
import net.minecraft.world.phys.Vec3;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Controlled integrated-server native packet fixtures. No live listener replay/injection or packet cancellation. */
public final class ReplayP2ServerFixtures {
    private ReplayP2ServerFixtures() { }

    public record Remote(ServerPlayer source, Connection unconnectedFixtureConnection) {
        public int id() { return source.getId(); }
        public UUID uuid() { return source.getUUID(); }
    }

    public static Remote remote(MinecraftServer server, ServerPlayer recipient, int networkId, int index,
                                double x, double y, double z, float bodyYaw, float headYaw) {
        if (!server.isSameThread() || !server.isSingleplayer()) throw new IllegalStateException("Controlled integrated server thread required");
        UUID identity = UUID.nameUUIDFromBytes(("ExpertPvP-P2-remote-" + index).getBytes(StandardCharsets.UTF_8));
        GameProfile profile = new GameProfile(identity, String.format(java.util.Locale.ROOT, "P2_Remote_%02d", index));
        ServerPlayer source = new ServerPlayer(server, recipient.level(), profile, ClientInformation.createDefault());
        // PlayerInfo's public constructor needs latency from a listener. This fixture listener has no channel,
        // is never placed in PlayerList, and never replaces the actual recipient/client connection.
        Connection fixtureConnection = new Connection(PacketFlow.SERVERBOUND);
        new ServerGamePacketListenerImpl(server, fixtureConnection, source, CommonListenerCookie.createInitial(profile, false));
        source.setId(networkId);
        source.setPos(x, y, z);
        source.setYRot(bodyYaw);
        source.setYHeadRot(headYaw);
        source.setNoGravity(true);
        recipient.connection.send(ClientboundPlayerInfoUpdatePacket.createPlayerInitializing(List.of(source)));
        recipient.connection.send(new ClientboundAddEntityPacket(networkId, identity, x, y, z, 0, bodyYaw,
                EntityType.PLAYER, 0, Vec3.ZERO, headYaw));
        metadata(recipient, source);
        return new Remote(source, fixtureConnection);
    }

    public static void rotation(ServerPlayer recipient, Remote remote, float yaw, float pitch, float headYaw) {
        remote.source().setYRot(yaw);
        remote.source().setXRot(pitch);
        remote.source().setYHeadRot(headYaw);
        recipient.connection.send(new ClientboundMoveEntityPacket.Rot(remote.id(), Mth.packDegrees(yaw), Mth.packDegrees(pitch), true));
        recipient.connection.send(new ClientboundRotateHeadPacket(remote.source(), Mth.packDegrees(headYaw)));
    }

    public static void pose(ServerPlayer recipient, Remote remote, Pose pose) {
        remote.source().setShiftKeyDown(pose == Pose.CROUCHING);
        remote.source().setSwimming(pose == Pose.SWIMMING);
        if (pose == Pose.FALL_FLYING) remote.source().startFallFlying();
        else remote.source().stopFallFlying();
        remote.source().setPose(pose);
        metadata(recipient, remote.source());
    }

    public static void equipment(ServerPlayer recipient, Remote remote, ItemStack main, ItemStack off) {
        remote.source().setItemSlot(EquipmentSlot.MAINHAND, main.copy());
        remote.source().setItemSlot(EquipmentSlot.OFFHAND, off.copy());
        recipient.connection.send(new ClientboundSetEquipmentPacket(remote.id(), List.of(
                Pair.of(EquipmentSlot.MAINHAND, main.copy()), Pair.of(EquipmentSlot.OFFHAND, off.copy()))));
    }

    public static void swing(ServerPlayer recipient, Remote remote, boolean offhand) {
        recipient.connection.send(new ClientboundAnimatePacket(remote.source(), offhand
                ? ClientboundAnimatePacket.SWING_OFF_HAND : ClientboundAnimatePacket.SWING_MAIN_HAND));
    }

    public static void teleport(ServerPlayer recipient, Remote remote, double x, double y, double z, float yaw, float pitch) {
        remote.source().setPos(x, y, z);
        remote.source().setYRot(yaw);
        remote.source().setXRot(pitch);
        recipient.connection.send(ClientboundTeleportEntityPacket.teleport(remote.id(),
                new PositionMoveRotation(new Vec3(x, y, z), Vec3.ZERO, yaw, pitch), Set.of(), true));
    }

    public static void metadata(ServerPlayer recipient, ServerPlayer source) {
        var dirty = source.getEntityData().packDirty();
        if (dirty != null && !dirty.isEmpty()) recipient.connection.send(new ClientboundSetEntityDataPacket(source.getId(), dirty));
    }

    public static void remove(ServerPlayer recipient, Remote remote) {
        recipient.connection.send(new ClientboundRemoveEntitiesPacket(remote.id()));
        recipient.connection.send(new ClientboundPlayerInfoRemovePacket(List.of(remote.uuid())));
        remote.source().getTextFilter().leave();
        remote.unconnectedFixtureConnection().disconnect(Component.literal("P2 controlled fixture complete"));
    }

    public static ItemStack customSword(boolean missingModel) {
        ItemStack sword = new ItemStack(Items.DIAMOND_SWORD);
        sword.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        sword.set(DataComponents.CUSTOM_MODEL_DATA, new CustomModelData(List.of(1.25f), List.of(true), List.of("p2-fixture"), List.of(0x12ABEF)));
        if (missingModel) sword.set(DataComponents.ITEM_MODEL, Identifier.fromNamespaceAndPath("expertpvp_test", "missing_p2_model"));
        return sword;
    }
}
