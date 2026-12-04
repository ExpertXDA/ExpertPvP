package dev.expertpvp.test;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.expertpvp.replay.p0.ReplayScreen;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Blocks;
import org.lwjgl.glfw.GLFW;

import javax.imageio.ImageIO;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Real Minecraft / integrated-server proof. No recorded-user fight or replay-network emulation. */
public final class ReplayP0AcceptanceTest implements FabricClientGameTest {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private final Path out = Path.of(System.getProperty("expertpvp.evidence", "evidence")).resolve("replay-p0");
    private final Map<String, Object> results = new LinkedHashMap<>();
    private final Map<String, Map<String, Object>> scenarios = new LinkedHashMap<>();
    private final Map<String, Object> measurements = new LinkedHashMap<>();
    private final List<String> artifacts = new ArrayList<>();
    private final List<Map<String, Object>> tickSamples = new ArrayList<>();
    private final List<Map<String, Object>> videoFrameTimes = new ArrayList<>();
    private final List<Map<String, Object>> retirementObservations = new ArrayList<>();
    private String activeCase;

    @FunctionalInterface private interface Task { void run() throws Exception; }
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }

    private void save() {
        try {
            Files.createDirectories(out);
            Files.writeString(out.resolve("results.json"), JSON.toJson(results));
        } catch (Exception ex) { throw new IllegalStateException("Cannot write P0 evidence", ex); }
    }

    private void scenario(String id, Task action) {
        activeCase = id;
        Map<String, Object> row = scenarios.computeIfAbsent(id, key -> {
            Map<String, Object> created = new LinkedHashMap<>();
            created.put("id", key); created.put("status", "NOT_RUN");
            return created;
        });
        long began = System.nanoTime();
        try {
            action.run();
            row.put("status", "PASS");
            row.put("reason", "Actual client/server assertions completed; see measured values and artifacts");
        } catch (Throwable ex) {
            row.put("status", "FAIL");
            row.put("reason", ex.toString());
            java.io.StringWriter stack = new java.io.StringWriter();
            ex.printStackTrace(new java.io.PrintWriter(stack));
            row.put("stack", stack.toString());
        }
        row.put("durationMs", (System.nanoTime() - began) / 1_000_000d);
        save();
        activeCase = null;
    }

    private void shot(ClientGameTestContext ctx, String name) throws Exception {
        long captureBeginNs = System.nanoTime();
        Path source = ctx.takeScreenshot("replay-p0-" + name);
        long captureEndNs = System.nanoTime();
        Path target = out.resolve("screenshots").resolve(name + ".png");
        Files.createDirectories(target.getParent());
        Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
        artifacts.add("screenshots/" + name + ".png");
        if (name.startsWith("video-")) videoFrameTimes.add(Map.of("file", "screenshots/" + name + ".png",
                "captureBeginMonotonicNs", captureBeginNs, "captureEndMonotonicNs", captureEndNs));
    }

    private ReplayScreen open(ClientGameTestContext ctx) {
        ReplayScreen screen = ctx.computeOnClient(mc -> {
            ReplayScreen created = new ReplayScreen(null);
            mc.setScreen(created);
            return created;
        });
        ctx.waitTicks(4);
        check(ctx.computeOnClient(mc -> mc.screen == screen), "Replay Screen did not remain open");
        check(ctx.computeOnClient(mc -> !screen.isPauseScreen()), "Viewer must not pause integrated server");
        return screen;
    }

    private void close(ClientGameTestContext ctx, ReplayScreen screen) {
        ctx.runOnClient(mc -> {
            screen.closeViewport();
            screen.closeViewport();
            if (mc.screen == screen) mc.setScreen(null);
        });
        ctx.waitTicks(2);
    }

    /** Store scalar diagnostics only; GPU references must never be reflected/serialized. */
    private Map<String, Object> diagnostics(ClientGameTestContext ctx, ReplayScreen screen) {
        return ctx.computeOnClient(mc -> {
            Object snapshot = screen.renderer().diagnosticSnapshot();
            Map<String, Object> fields = new LinkedHashMap<>();
            for (var component : snapshot.getClass().getRecordComponents()) {
                Class<?> type = component.getType();
                if (type.isPrimitive() || type == String.class) {
                    try { fields.put(component.getName(), component.getAccessor().invoke(snapshot)); }
                    catch (ReflectiveOperationException ex) { throw new IllegalStateException(ex); }
                }
            }
            return fields;
        });
    }

    private static Number number(Map<String, Object> diagnostics, String key) {
        Object value = diagnostics.get(key);
        check(value instanceof Number, "Missing numeric renderer diagnostic: " + key);
        return (Number) value;
    }

    private void assertFreed(ClientGameTestContext ctx, ReplayScreen screen) {
        Map<String, Object> before = diagnostics(ctx, screen);
        Map<String, Object> observation = new LinkedHashMap<>();
        observation.put("scenario", activeCase == null ? "teardown" : activeCase);
        observation.put("beforeWait", before);
        retirementObservations.add(observation);
        try {
            int waited = ctx.waitFor(mc -> screen.renderer().diagnosticSnapshot().resourcesFreed(), 100);
            observation.put("waitedClientTicks", waited);
        } catch (AssertionError failure) {
            observation.put("afterTimeout", diagnostics(ctx, screen));
            save();
            throw new AssertionError("Owned GPU retirement did not finish within 100 client ticks: " + diagnostics(ctx, screen), failure);
        }
        Map<String, Object> state = diagnostics(ctx, screen);
        observation.put("afterWait", state);
        check(Boolean.TRUE.equals(state.get("closed")), "Viewer renderer has not closed");
        check(number(state, "ownedGpuBytes").longValue() == 0, "Viewer retains owned GPU allocations after close");
        check(number(state, "retiredGpuBytes").longValue() == 0, "Viewer retains retired GPU allocations after close");
        check(Boolean.TRUE.equals(state.get("resourcesFreed")), "Viewer resources not freed");
    }

    private void assertIdentity(ClientGameTestContext ctx, ReplayP0Probe.Identity identity) {
        String mismatch = ctx.computeOnClient(identity::mismatch);
        check(mismatch == null, "Changed live identity: " + mismatch);
        check(ReplayP0Probe.violation() == null, "Frame observer recorded live identity swap: " + ReplayP0Probe.violation());
    }

    private void fboShot(ClientGameTestContext ctx, ReplayScreen screen, String name) throws Exception {
        Path target = out.resolve("screenshots/" + name + ".png");
        Files.createDirectories(target.getParent());
        CompletableFuture<Void> complete = new CompletableFuture<>();
        ctx.runOnClient(mc -> Screenshot.takeScreenshot(screen.renderer().ownTarget(), image -> {
            try (image) { image.writeToFile(target); complete.complete(null); }
            catch (Throwable ex) { complete.completeExceptionally(ex); }
        }));
        ctx.waitFor(mc -> complete.isDone(), 200);
        complete.get(1, TimeUnit.SECONDS);
        artifacts.add("screenshots/" + name + ".png");
    }

    private void encodeVideo() throws Exception {
        check(videoFrameTimes.size() == 48, "Expected exactly 48 actual captured frames");
        StringBuilder concat = new StringBuilder("ffconcat version 1.0\n");
        for (int i = 0; i < videoFrameTimes.size(); i++) {
            Map<String, Object> row = videoFrameTimes.get(i);
            long begin = ((Number) row.get("captureBeginMonotonicNs")).longValue();
            long next = i + 1 < videoFrameTimes.size()
                    ? ((Number) videoFrameTimes.get(i + 1).get("captureBeginMonotonicNs")).longValue()
                    : begin + ((Number) row.get("captureEndMonotonicNs")).longValue() - begin;
            concat.append("file '").append(row.get("file")).append("'\noption framerate 1000\nduration ")
                    .append(String.format(Locale.ROOT, "%.9f", Math.max(1_000_000L, next - begin) / 1_000_000_000d)).append('\n');
        }
        concat.append("file '").append(videoFrameTimes.getLast().get("file")).append("'\noption framerate 1000\n");
        Files.writeString(out.resolve("frames.ffconcat"), concat);
        Files.writeString(out.resolve("frame-times.json"), JSON.toJson(videoFrameTimes));
        List<String> command = List.of("ffmpeg", "-y", "-safe", "0", "-f", "concat", "-i", "frames.ffconcat",
                "-c:v", "libx264", "-crf", "18", "-fps_mode", "vfr", "-pix_fmt", "yuv420p", "-movflags", "+faststart", "viewport.mp4");
        measurements.put("videoCommand", command);
        Process process = new ProcessBuilder(command).directory(out.toFile()).redirectErrorStream(true).redirectOutput(out.resolve("ffmpeg.log").toFile()).start();
        if (!process.waitFor(40, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("ffmpeg did not finish within 40 seconds");
        }
        check(process.exitValue() == 0 && Files.size(out.resolve("viewport.mp4")) > 4096, "Actual PNG-sequence MP4 encoding failed");
        Files.writeString(out.resolve("video-description.txt"), "48 consecutive actual client-game-test screenshots, one test tick apart. Variable-frame-rate MP4 uses measured monotonic capture-begin intervals from frame-times.json, with 1 ms encoding quantization and one repeated final frame to retain its duration. Synthetic P0 viewport and live background; this is visual evidence, not a frame-pacing benchmark.\n");
        artifacts.add("viewport.mp4");
        artifacts.add("ffmpeg.log");
        artifacts.add("video-description.txt");
        artifacts.add("frames.ffconcat");
        artifacts.add("frame-times.json");
    }

    @Override public void runTest(ClientGameTestContext ctx) {
        if (!Boolean.getBoolean("expertpvp.replayP0")) return;
        results.put("startedUtc", Instant.now().toString());
        results.put("scope", "P0 synthetic isolated own-mesh viewport; controlled integrated server only. No captured fight, EPRJ/storage/reader lease/async seek worker or vanilla visual fidelity claim.");
        results.put("environment", Map.of("java", System.getProperty("java.runtime.version"), "os", System.getProperty("os.name"),
                "minecraft", "1.21.11", "development", FabricLoader.getInstance().isDevelopmentEnvironment()));
        for (int i = 1; i <= 10; i++) {
            String id = String.format(Locale.ROOT, "ISO-%02d", i);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", id); row.put("status", "NOT_RUN"); row.put("reason", "Not reached by this client run");
            scenarios.put(id, row);
        }
        results.put("scenarios", scenarios);
        results.put("measured", measurements);
        results.put("artifactPaths", artifacts);
        results.put("tickSamples", tickSamples);
        results.put("resourceRetirementObservations", retirementObservations);
        save();
        try {
            ctx.runOnClient(mc -> {
                mc.options.guiScale().set(2);
                mc.getWindow().setWindowed(1280, 720);
                mc.options.pauseOnLostFocus = false;
                mc.options.enableVsync().set(false);
                mc.options.framerateLimit().set(120);
                mc.options.renderDistance().set(5);
                mc.options.simulationDistance().set(5);
                mc.resizeDisplay();
                mc.setScreen(null);
            });
            TestSingleplayerContext world = ctx.worldBuilder().create();
            try {
                setupWorld(ctx, world);
                ReplayP0Probe.Identity identity = ctx.computeOnClient(ReplayP0Probe.Identity::capture);
                measurements.put("entryIdentities", identity.ids());
                ctx.runOnClient(ReplayP0Probe::start);
                for (int i = 0; i < 8; i++) { ctx.waitTick(); shot(ctx, String.format(Locale.ROOT, "baseline-hud-%02d", i)); }
                ctx.waitTicks(30);
                Map<String, Long> idleBefore = ReplayP0Probe.packetSnapshot();
                ctx.waitTicks(40);
                Map<String, Long> idleAfter = ReplayP0Probe.packetSnapshot();
                measurements.put("idle40Ticks", packetDelta(idleBefore, idleAfter));
                // Positive control: one real air swing before opening the viewer proves the typed action observer is live.
                long swingBefore = ReplayP0Probe.value("out/ServerboundSwingPacket");
                ctx.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
                ctx.waitTicks(2);
                measurements.put("observerPositiveControl", Map.of("action", "Actual gameplay air swing before viewer",
                        "observedSwingPackets", ReplayP0Probe.value("out/ServerboundSwingPacket") - swingBefore,
                        "counterImplementation", "instanceof mapped packet types plus stable protocol Identifier; never runtime class-name strings"));

                ReplayScreen screen = open(ctx);
                scenario("ISO-10", () -> {
                    ctx.runOnClient(mc -> {
                        var own = screen.renderer().ownTarget();
                        var main = mc.getMainRenderTarget();
                        check(own != main, "Viewer shares main render target");
                        check(own.getColorTexture() != null && own.getDepthTexture() != null, "Missing owned color or depth");
                        check(own.getColorTexture() != main.getColorTexture(), "Viewer shares main color texture");
                        check(own.getDepthTexture() != main.getDepthTexture(), "Viewer shares main depth texture");
                    });
                    measurements.put("initialViewport", diagnostics(ctx, screen));
                    shot(ctx, "viewport-live-background");
                    assertIdentity(ctx, identity);
                });
                scenario("ISO-03", () -> inputIsolation(ctx, screen, identity));
                scenario("ISO-02", () -> depthFixture(ctx, screen));
                scenario("ISO-01", () -> liveTicks(ctx, world, screen, identity));
                scenario("ISO-08", () -> {
                    Map<String, Long> packets = ReplayP0Probe.packetSnapshot();
                    check(packets.getOrDefault("in/ClientboundKeepAlivePacket", 0L) >= 4, "Controlled keepalive requests did not arrive");
                    check(packets.getOrDefault("out/ServerboundKeepAlivePacket", 0L) >= 4, "Vanilla keepalive responses missing");
                    check(packets.getOrDefault("applied/keepaliveAccepted", 0L) >= 4, "Controlled server did not accept vanilla keepalive responses");
                    check(packets.getOrDefault("applied/controlledChat", 0L) >= 4, "Controlled chat did not reach real handler");
                    check(packets.getOrDefault("applied/correction", 0L) >= 4, "Position corrections did not reach real handler");
                    check(packets.getOrDefault("out/ServerboundAcceptTeleportationPacket", 0L) >= 4, "Teleport acknowledgements missing");
                    measurements.put("controlledPackets", packets);
                    assertIdentity(ctx, identity);
                });
                close(ctx, screen);
                scenario("ISO-04", () -> repeatedClose(ctx, identity));
                scenario("ISO-05", () -> faults(ctx, identity));
                scenario("ISO-06", () -> reload(ctx, identity));
                ReplayP0Probe.stopIdentityChecks();
                scenario("ISO-09", () -> deathRespawn(ctx, world));
                scenario("P0-WORLD-CHANGE", () -> worldTransition(ctx, world));
                ReplayScreen disconnectScreen = open(ctx);
                long beforeSeek = number(diagnostics(ctx, disconnectScreen), "generation").longValue();
                ctx.runOnClient(mc -> { disconnectScreen.seekUs(4_000_000); });
                measurements.put("disconnectSeekBeforeGeneration", beforeSeek);
                // Native TestSingleplayerContext.close disconnects between seek request and the next explicit test draw.
                scenario("ISO-07", () -> {
                    world.close();
                    ctx.waitTicks(4);
                    assertFreed(ctx, disconnectScreen);
                    check(ctx.computeOnClient(mc -> mc.level == null && mc.player == null && mc.getConnection() == null), "Native disconnect did not clear live context");
                    Map<String, Object> closed = diagnostics(ctx, disconnectScreen);
                    check(number(closed, "generation").longValue() > beforeSeek, "Seek/disconnect generation did not advance");
                    measurements.put("disconnectAfterSeek", closed);
                    measurements.put("disconnectScope", "Real native disconnect after synchronous synthetic seek request; no file lease exists and no concurrent seek worker exists in P0. Concurrent seek-worker cancellation belongs to P4.");
                    shot(ctx, "disconnected-after-seek");
                });
            } finally {
                if (ctx.computeOnClient(mc -> mc.level != null)) world.close();
            }
        } catch (Throwable ex) {
            results.put("harnessFailure", ex.toString());
            if (activeCase != null) scenarios.get(activeCase).put("reason", ex.toString());
        } finally {
            ReplayP0Probe.stop();
            measurements.put("frameIdentityChecks", ReplayP0Probe.checks());
            measurements.put("frameIdentityViolation", String.valueOf(ReplayP0Probe.violation()));
            results.put("finishedUtc", Instant.now().toString());
            save();
        }
        long failures = scenarios.values().stream().filter(row -> !"PASS".equals(row.get("status"))).count();
        check(failures == 0 && !results.containsKey("harnessFailure"), "P0 gate has " + failures + " non-PASS scenarios; inspect " + out.resolve("results.json"));
    }

    private void setupWorld(ClientGameTestContext ctx, TestSingleplayerContext world) {
        world.getServer().runOnServer(server -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            var level = player.level();
            for (int x = -5; x <= 5; x++) for (int z = -5; z <= 5; z++) level.setBlock(new BlockPos(x, 69, z), Blocks.SMOOTH_STONE.defaultBlockState(), 3);
            level.setBlock(new BlockPos(4, 70, 4), Blocks.GOLD_BLOCK.defaultBlockState(), 3);
            player.connection.teleport(.5, 70, .5, 0, 0);
        });
        ctx.waitFor(mc -> mc.player != null && Math.abs(mc.player.getY() - 70) < .05, 400);
        world.getClientWorld().waitForChunksRender();
        ctx.waitTicks(20);
    }

    private static Map<String, Long> packetDelta(Map<String, Long> before, Map<String, Long> after) {
        Map<String, Long> delta = new LinkedHashMap<>();
        after.forEach((key, value) -> { long change = value - before.getOrDefault(key, 0L); if (change != 0) delta.put(key, change); });
        return delta;
    }

    private void inputIsolation(ClientGameTestContext ctx, ReplayScreen screen, ReplayP0Probe.Identity identity) throws Exception {
        check(ReplayP0Probe.value("out/ServerboundSwingPacket") > 0, "Positive-control gameplay swing did not reach the typed packet observer");
        var pose = ctx.computeOnClient(mc -> new double[]{mc.player.getX(), mc.player.getY(), mc.player.getZ(), mc.player.getYRot(), mc.player.getXRot()});
        Map<String, Object> replayBefore = diagnostics(ctx, screen);
        Map<String, Long> before = ReplayP0Probe.packetSnapshot();
        int width = ctx.computeOnClient(mc -> mc.screen.width), height = ctx.computeOnClient(mc -> mc.screen.height);
        ctx.getInput().setCursorPos(width / 2d, height / 2d);
        ctx.getInput().holdKey(GLFW.GLFW_KEY_W);
        ctx.getInput().holdKey(GLFW.GLFW_KEY_A);
        ctx.getInput().holdMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        ctx.waitTicks(8);
        ctx.getInput().moveCursor(62, 21);
        ctx.waitTicks(4);
        ctx.getInput().releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
        ctx.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_RIGHT);
        ctx.getInput().releaseKey(GLFW.GLFW_KEY_W);
        ctx.getInput().releaseKey(GLFW.GLFW_KEY_A);
        ctx.getInput().pressKey(GLFW.GLFW_KEY_S);
        ctx.getInput().pressKey(GLFW.GLFW_KEY_D);
        ctx.getInput().typeChars("P0 input");
        ctx.getInput().scroll(1);
        ctx.waitTicks(8);
        Map<String, Long> after = ReplayP0Probe.packetSnapshot();
        Map<String, Long> delta = packetDelta(before, after);
        measurements.put("viewerInputPackets", delta);
        for (String key : List.of("out/ServerboundInteractPacket", "out/ServerboundPlayerActionPacket", "out/ServerboundUseItemPacket",
                "out/ServerboundUseItemOnPacket", "out/ServerboundSwingPacket", "out/ServerboundPlayerCommandPacket",
                "out/gameplayActions", "out/activePlayerInput", "out/movementRotation"))
            check(ReplayP0Probe.difference(before, after, key) == 0, "Viewer input produced gameplay packet: " + key);
        ctx.runOnClient(mc -> {
            check(Math.abs(mc.player.getX() - pose[0]) < .001 && Math.abs(mc.player.getY() - pose[1]) < .001 && Math.abs(mc.player.getZ() - pose[2]) < .001, "Viewport input moved live player");
            check(mc.player.getYRot() == (float) pose[3] && mc.player.getXRot() == (float) pose[4], "Viewport input rotated live player");
            check(mc.level.getBlockState(new BlockPos(4, 70, 4)).is(Blocks.GOLD_BLOCK), "Viewport input mutated live marker block");
        });
        Map<String, Object> replayAfter = diagnostics(ctx, screen);
        check(!replayBefore.get("cameraYaw").equals(replayAfter.get("cameraYaw")) || !replayBefore.get("cameraX").equals(replayAfter.get("cameraX")), "Input did not change owned replay camera");
        measurements.put("inputReplayCameraBefore", replayBefore);
        measurements.put("inputReplayCameraAfter", replayAfter);
        assertIdentity(ctx, identity);
        shot(ctx, "input-isolated");
    }

    private void depthFixture(ClientGameTestContext ctx, ReplayScreen screen) throws Exception {
        ctx.runOnClient(mc -> { screen.setPaused(true); screen.seekUs(1_000_000); screen.setCameraPreset(3); });
        ctx.waitTicks(4);
        fboShot(ctx, screen, "depth-occlusion-owned-target");
        var image = ImageIO.read(out.resolve("screenshots/depth-occlusion-owned-target.png").toFile());
        check(image != null && image.getWidth() > 64 && image.getHeight() > 64, "Owned FBO readback is empty");
        int rgb = image.getRGB(image.getWidth() / 2, image.getHeight() / 2);
        int red = rgb >>> 16 & 255, green = rgb >>> 8 & 255, blue = rgb & 255;
        check(red > 60 && red > green * 1.6 && red > blue * 1.3, "Near red cube did not occlude later-submitted far green cube: " + Integer.toHexString(rgb));
        measurements.put("depthProbe", Map.of("rgb", List.of(red, green, blue), "pixelX", image.getWidth() / 2, "pixelY", image.getHeight() / 2,
                "expected", "Near red cube submitted before far green cube remains visible through owned depth attachment", "scope", "Own bounded material/player/projectile adapters; vanilla-model fidelity is separate"));
        ctx.runOnClient(mc -> { screen.setCameraPreset(0); screen.seekUs(0); screen.setPaused(false); });
        ctx.waitTicks(4);
        fboShot(ctx, screen, "synthetic-two-poses-projectile");
        shot(ctx, "synthetic-two-poses-projectile-gui");
        measurements.put("sceneDiagnostics", diagnostics(ctx, screen));
        // The projectile lies between the two different poses at exactly 2 s. This also checks stale model-state reuse.
        ctx.runOnClient(mc -> { screen.setPaused(true); screen.setCameraPreset(1); screen.seekUs(2_000_000); });
        ctx.waitTicks(4);
        fboShot(ctx, screen, "paused-two-poses-projectile-t2-a");
        shot(ctx, "paused-two-poses-projectile-t2-gui");
        Map<String, Object> first = diagnostics(ctx, screen);
        check(number(first, "timeUs").longValue() == 2_000_000, "Paused scene did not retain its exact selected time");
        ctx.runOnClient(mc -> screen.seekUs(0));
        ctx.waitTicks(3);
        ctx.runOnClient(mc -> screen.seekUs(2_000_000));
        ctx.waitTicks(3);
        fboShot(ctx, screen, "paused-two-poses-projectile-t2-b");
        Map<String, Object> second = diagnostics(ctx, screen);
        check(first.get("sceneHash").equals(second.get("sceneHash")), "Fixed-time scene hash depends on seek history");
        var before = ImageIO.read(out.resolve("screenshots/paused-two-poses-projectile-t2-a.png").toFile());
        var after = ImageIO.read(out.resolve("screenshots/paused-two-poses-projectile-t2-b.png").toFile());
        check(before.getWidth() == after.getWidth() && before.getHeight() == after.getHeight(), "Fixed-time FBO readback changed size");
        long different = 0;
        for (int y = 0; y < before.getHeight(); y++) for (int x = 0; x < before.getWidth(); x++)
            if (before.getRGB(x, y) != after.getRGB(x, y)) different++;
        measurements.put("pausedSeekPixelCheck", Map.of("selectedTimeUs", 2_000_000, "seekHistoryUs", List.of(2_000_000, 0, 2_000_000),
                "sceneHash", first.get("sceneHash"), "pixels", (long) before.getWidth() * before.getHeight(),
                "differentPixels", different, "scope", "Exact own synthetic P0 scene at fixed camera/time; no general EPRJ seek/fidelity claim"));
        check(different == 0, "Paused fixed-time images differ after round-trip seek: " + different + " pixels");
        ctx.runOnClient(mc -> { screen.setCameraPreset(0); screen.seekUs(0); screen.setPaused(false); });
        ctx.waitTicks(3);
    }

    private void liveTicks(ClientGameTestContext ctx, TestSingleplayerContext world, ReplayScreen screen, ReplayP0Probe.Identity identity) throws Exception {
        int startTick = world.getServer().computeOnServer(server -> server.getTickCount());
        measurements.put("serverStartTick", startTick);
        for (int i = 0; i < 48; i++) { ctx.waitTick(); shot(ctx, String.format(Locale.ROOT, "video-%03d", i)); }
        int iterations = 0;
        int nextChallenge = 0;
        while (world.getServer().computeOnServer(server -> server.getTickCount()) - startTick < 1000) {
            int elapsed = world.getServer().computeOnServer(server -> server.getTickCount()) - startTick;
            if (elapsed >= nextChallenge && nextChallenge < 1000) {
                int seq = nextChallenge / 200;
                world.getServer().runOnServer(server -> {
                    var player = server.getPlayerList().getPlayers().getFirst();
                    ((ReplayP0KeepAliveBridge) player.connection).expertpvp$testChallenge(0x50300000L + seq);
                    player.sendSystemMessage(Component.literal("EXPERTPVP P0 CONTROLLED chat " + seq));
                    player.connection.teleport(.5 + seq * .25, 70, .5, seq * 7, 0);
                });
                nextChallenge += 200;
            }
            ctx.waitTicks(20);
            assertIdentity(ctx, identity);
            check(ctx.computeOnClient(mc -> mc.screen == screen), "Viewer closed during 1000 live server ticks");
            Map<String, Object> sample = new LinkedHashMap<>();
            sample.put("serverTick", world.getServer().computeOnServer(server -> server.getTickCount()));
            sample.put("clientGameTime", ctx.computeOnClient(mc -> mc.level.getGameTime()));
            sample.put("checks", ReplayP0Probe.checks());
            tickSamples.add(sample);
            if (++iterations > 150) throw new AssertionError("Server did not progress 1000 ticks within 3000 client test ticks");
            save();
        }
        int endTick = world.getServer().computeOnServer(server -> server.getTickCount());
        measurements.put("serverEndTick", endTick);
        measurements.put("serverTicksWhileViewerOpen", endTick - startTick);
        check(endTick - startTick >= 1000, "Live server tick proof is below 1000");
        check(ReplayP0Probe.checks() >= 2000, "Insufficient continuous frame identity checks");
        measurements.put("livePlayerAfterCorrections", ctx.computeOnClient(mc -> List.of(mc.player.getX(), mc.player.getY(), mc.player.getZ(), (double) mc.player.getYRot())));
        encodeVideo();
    }

    private void repeatedClose(ClientGameTestContext ctx, ReplayP0Probe.Identity identity) throws Exception {
        List<Map<String, Object>> runs = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            ReplayScreen screen = open(ctx);
            ctx.runOnClient(mc -> screen.seekUs(1_000_000));
            ctx.waitTick();
            close(ctx, screen);
            assertFreed(ctx, screen);
            assertIdentity(ctx, identity);
            runs.add(diagnostics(ctx, screen));
        }
        measurements.put("repeatedOpenClose", runs);
        shot(ctx, "restored-after-12-closes");
    }

    private void faults(ClientGameTestContext ctx, ReplayP0Probe.Identity identity) throws Exception {
        ReplayScreen failed = open(ctx);
        ctx.runOnClient(mc -> failed.injectNextDrawFailure());
        ctx.waitFor(mc -> mc.screen != failed, 60);
        assertFreed(ctx, failed);
        Object error = diagnostics(ctx, failed).get("lastError");
        check(error != null && !error.toString().isBlank(), "Injected draw failure has no diagnostic");
        assertIdentity(ctx, identity);
        shot(ctx, "restored-after-draw-exception");
        measurements.put("drawException", diagnostics(ctx, failed));
        ReplayScreen closed = open(ctx);
        ctx.runOnClient(mc -> closed.injectCloseDuringNextDraw());
        ctx.waitFor(mc -> mc.screen != closed, 60);
        assertFreed(ctx, closed);
        assertIdentity(ctx, identity);
        measurements.put("closeDuringSubmission", diagnostics(ctx, closed));
    }

    private void reload(ClientGameTestContext ctx, ReplayP0Probe.Identity identity) throws Exception {
        ReplayScreen screen = open(ctx);
        long generation = number(diagnostics(ctx, screen), "generation").longValue();
        ctx.runOnClient(mc -> mc.reloadResourcePacks());
        ctx.waitFor(mc -> mc.getOverlay() == null, 600);
        ctx.waitTicks(8);
        Map<String, Object> state = diagnostics(ctx, screen);
        check(number(state, "generation").longValue() > generation, "Reload did not invalidate renderer generation");
        if (ctx.computeOnClient(mc -> mc.screen == screen)) {
            check(number(state, "ownedGpuBytes").longValue() > 0, "Renderer did not rebuild owned resources after reload");
            shot(ctx, "resource-reload-regenerated");
        } else {
            assertFreed(ctx, screen);
            shot(ctx, "resource-reload-safe-close");
        }
        assertIdentity(ctx, identity);
        measurements.put("resourceReload", state);
        close(ctx, screen);
        assertFreed(ctx, screen);
    }

    private void deathRespawn(ClientGameTestContext ctx, TestSingleplayerContext world) throws Exception {
        ReplayScreen screen = open(ctx);
        Object oldPlayer = ctx.computeOnClient(mc -> mc.player);
        Object connection = ctx.computeOnClient(mc -> mc.getConnection());
        Object target = ctx.computeOnClient(mc -> mc.getMainRenderTarget());
        world.getServer().runCommand("kill @a");
        ctx.waitFor(mc -> mc.player != null && mc.player.isDeadOrDying(), 200);
        ctx.waitFor(mc -> mc.screen != screen, 40);
        try {
            assertFreed(ctx, screen);
            shot(ctx, "viewer-closed-on-death");
        } finally {
            // Restore the controlled fixture even when a retirement assertion fails, so later scenarios still run.
            ctx.waitTicks(22);
            ctx.runOnClient(mc -> mc.player.respawn());
            ctx.waitFor(mc -> mc.player != null && !mc.player.isDeadOrDying() && mc.player != oldPlayer, 400);
            ctx.waitTicks(8);
            ctx.runOnClient(mc -> {
                check(mc.getConnection() == connection, "Death unexpectedly replaced connection");
                check(mc.getMainRenderTarget() == target, "Death unexpectedly replaced main target");
                mc.setScreen(null);
            });
        }
        shot(ctx, "gameplay-restored-after-respawn");
        measurements.put("deathRespawn", diagnostics(ctx, screen));
    }

    private void worldTransition(ClientGameTestContext ctx, TestSingleplayerContext world) throws Exception {
        ReplayScreen screen = open(ctx);
        Object oldLevel = ctx.computeOnClient(mc -> mc.level);
        Object connection = ctx.computeOnClient(mc -> mc.getConnection());
        world.getServer().runCommand("execute as @a in minecraft:the_nether run tp @s 0 90 0");
        ctx.waitFor(mc -> mc.level != null && mc.level != oldLevel, 400);
        ctx.waitTicks(8);
        check(ctx.computeOnClient(mc -> mc.screen != screen), "World transition did not close viewer");
        assertFreed(ctx, screen);
        check(ctx.computeOnClient(mc -> mc.getConnection() == connection), "Dimension transition unexpectedly replaced live connection");
        measurements.put("worldTransition", Map.of("status", "PASS", "renderer", diagnostics(ctx, screen)));
        shot(ctx, "viewer-closed-on-world-change");
        world.getServer().runCommand("execute as @a in minecraft:overworld run tp @s 0.5 70 0.5");
        ctx.waitFor(mc -> mc.level != null && mc.level == oldLevel || mc.level != null && mc.level.dimension() == net.minecraft.world.level.Level.OVERWORLD, 400);
        ctx.waitTicks(6);
    }
}
