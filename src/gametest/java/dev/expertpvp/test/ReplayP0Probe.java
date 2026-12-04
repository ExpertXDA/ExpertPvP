package dev.expertpvp.test;

import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.network.protocol.game.*;
import net.minecraft.world.entity.player.Input;

import java.util.LinkedHashMap;
import java.util.Map;

/** Test-mod observer only. No injection is cancellable and no packet is altered. */
public final class ReplayP0Probe {
    private static volatile boolean enabled;
    private static Identity expected;
    private static String violation;
    private static long frameChecks;
    private static final Map<String, Long> packets = new LinkedHashMap<>();

    private ReplayP0Probe() { }

    public record Identity(Object level, Object player, Object listener, Object connection,
                           Object cameraEntity, Object mainCamera, Object timer,
                           Object target, Object gameMode) {
        public static Identity capture(Minecraft mc) {
            var listener = mc.getConnection();
            return new Identity(mc.level, mc.player, listener, listener == null ? null : listener.getConnection(),
                    mc.getCameraEntity(), mc.gameRenderer.getMainCamera(), mc.getDeltaTracker(),
                    mc.getMainRenderTarget(), mc.gameMode);
        }

        public String mismatch(Minecraft mc) {
            Identity actual = capture(mc);
            if (level != actual.level) return "Minecraft.level";
            if (player != actual.player) return "Minecraft.player";
            if (listener != actual.listener) return "Minecraft.connection listener";
            if (connection != actual.connection) return "Connection";
            if (cameraEntity != actual.cameraEntity) return "camera entity";
            if (mainCamera != actual.mainCamera) return "GameRenderer.mainCamera";
            if (timer != actual.timer) return "DeltaTracker/timer";
            if (target != actual.target) return "mainRenderTarget";
            if (gameMode != actual.gameMode) return "gameMode";
            return null;
        }

        public Map<String, Integer> ids() {
            Map<String, Integer> ids = new LinkedHashMap<>();
            ids.put("level", System.identityHashCode(level));
            ids.put("player", System.identityHashCode(player));
            ids.put("listener", System.identityHashCode(listener));
            ids.put("connection", System.identityHashCode(connection));
            ids.put("cameraEntity", System.identityHashCode(cameraEntity));
            ids.put("mainCamera", System.identityHashCode(mainCamera));
            ids.put("timer", System.identityHashCode(timer));
            ids.put("mainTarget", System.identityHashCode(target));
            ids.put("gameMode", System.identityHashCode(gameMode));
            return ids;
        }
    }

    public static synchronized void start(Minecraft mc) {
        expected = Identity.capture(mc);
        violation = null;
        frameChecks = 0;
        packets.clear();
        enabled = true;
    }

    public static synchronized void stopIdentityChecks() { expected = null; }
    public static synchronized void stop() { enabled = false; expected = null; }

    public static synchronized void frame(Minecraft mc) {
        if (!enabled || expected == null) return;
        frameChecks++;
        String mismatch = expected.mismatch(mc);
        if (mismatch != null && violation == null) violation = mismatch;
    }

    public static synchronized void packet(Connection connection, Packet<?> packet, boolean outgoing) {
        if (!enabled || connection.getReceiving() != PacketFlow.CLIENTBOUND) return;
        String direction = outgoing ? "out/" : "in/";
        // JVM class names are intermediary names in a remapped production JAR. Never use them as assertions.
        count("protocol/" + direction + packet.type().id());
        String alias = stableAlias(packet);
        if (alias != null) count(direction + alias);
        if (outgoing && isGameplayAction(packet)) count("out/gameplayActions");
        if (outgoing && packet instanceof ServerboundPlayerInputPacket input && !input.input().equals(Input.EMPTY))
            count("out/activePlayerInput");
        if (outgoing && packet instanceof ServerboundMovePlayerPacket move) {
            count("out/movement");
            if (move.hasPosition()) count("out/movementPosition");
            if (move.hasRotation()) count("out/movementRotation");
        }
    }

    private static String stableAlias(Packet<?> packet) {
        if (packet instanceof ClientboundKeepAlivePacket) return "ClientboundKeepAlivePacket";
        if (packet instanceof ServerboundKeepAlivePacket) return "ServerboundKeepAlivePacket";
        if (packet instanceof ClientboundPlayerPositionPacket) return "ClientboundPlayerPositionPacket";
        if (packet instanceof ClientboundSystemChatPacket) return "ClientboundSystemChatPacket";
        if (packet instanceof ServerboundAcceptTeleportationPacket) return "ServerboundAcceptTeleportationPacket";
        if (packet instanceof ServerboundInteractPacket) return "ServerboundInteractPacket";
        if (packet instanceof ServerboundPlayerActionPacket) return "ServerboundPlayerActionPacket";
        if (packet instanceof ServerboundSwingPacket) return "ServerboundSwingPacket";
        if (packet instanceof ServerboundUseItemPacket) return "ServerboundUseItemPacket";
        if (packet instanceof ServerboundUseItemOnPacket) return "ServerboundUseItemOnPacket";
        if (packet instanceof ServerboundPlayerCommandPacket) return "ServerboundPlayerCommandPacket";
        if (packet instanceof ServerboundPlayerInputPacket) return "ServerboundPlayerInputPacket";
        if (packet instanceof ServerboundMovePlayerPacket) return "ServerboundMovePlayerPacket";
        return null;
    }

    private static boolean isGameplayAction(Packet<?> packet) {
        return packet instanceof ServerboundInteractPacket || packet instanceof ServerboundPlayerActionPacket
                || packet instanceof ServerboundSwingPacket || packet instanceof ServerboundUseItemPacket
                || packet instanceof ServerboundUseItemOnPacket || packet instanceof ServerboundPlayerCommandPacket;
    }

    public static synchronized void applied(String name) {
        if (enabled) count("applied/" + name);
    }

    private static void count(String key) { packets.merge(key, 1L, Long::sum); }

    public static synchronized Map<String, Long> packetSnapshot() { return new LinkedHashMap<>(packets); }
    public static synchronized long value(String name) { return packets.getOrDefault(name, 0L); }
    public static synchronized long checks() { return frameChecks; }
    public static synchronized String violation() { return violation; }

    public static long difference(Map<String, Long> before, Map<String, Long> after, String key) {
        return after.getOrDefault(key, 0L) - before.getOrDefault(key, 0L);
    }
}
