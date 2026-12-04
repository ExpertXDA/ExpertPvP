package dev.expertpvp.test;

import com.google.gson.*;
import dev.expertpvp.analytics.AnalyticsModel.*;
import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.duel.*;
import dev.expertpvp.duel.lifecycle.*;
import dev.expertpvp.modules.*;
import dev.expertpvp.replay.capture.CaptureStatus;
import dev.expertpvp.replay.model.EprjModel;
import dev.expertpvp.replay.storage.EprjJournalReader;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.*;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.world.level.block.Blocks;

import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/** Additional native MATCH-11 proof; the cohesive P3 acceptance input remains unchanged. */
public final class ReplayP3ConflictAcceptanceTest implements FabricClientGameTest {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting()
        .registerTypeHierarchyAdapter(Path.class, (JsonSerializer<Path>) (p, t, c) -> new JsonPrimitive(p.toString())).create();
    private static final float LOW_CONFIDENCE = .35f;
    private final Path out = Path.of(System.getProperty("expertpvp.evidence", "evidence")).resolve("replay-p3-conflict");
    private final Map<String, Object> result = new LinkedHashMap<>();
    private final List<Map<String, Object>> frames = new ArrayList<>();
    private final List<Map<String, Object>> hashes = new ArrayList<>();
    private final List<LifecycleEvent> events = new ArrayList<>();
    private ExpertPvPClient app;

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    @Override public void runTest(ClientGameTestContext ctx) {
        if (!Boolean.getBoolean("expertpvp.replayP3Conflict")) return;
        app = ExpertPvPClient.instance();
        result.put("id", "MATCH-11");
        result.put("status", "NOT_RUN");
        result.put("startedUtc", Instant.now().toString());
        result.put("scope", "Additional native SYSTEM packet conflict/low-confidence diagnostic UI proof. Literal QA profile; not external server phrase verification or the P4 Combat Review UI.");
        result.put("fileHashes", hashes);
        TestSingleplayerContext world = null;
        AutoCloseable subscription = null;
        try {
            save();
            ctx.runOnClient(mc -> {
                mc.options.guiScale().set(2);
                mc.getWindow().setWindowed(1280, 720);
                mc.options.pauseOnLostFocus = false;
                mc.options.enableVsync().set(false);
                mc.options.renderDistance().set(5);
                mc.options.simulationDistance().set(5);
                mc.resizeDisplay();
                mc.setScreen(null);
            });
            world = ctx.worldBuilder().create();
            setup(ctx, world);
            configure(ctx);
            subscription = ctx.computeOnClient(mc -> app.duels().lifecycle().subscribe(events::add));
            settings(ctx, true, true);
            say(world, "P3 CONFLICT ACCEPTED");
            ctx.waitFor(mc -> app.duels().lifecycle().snapshot().active(), 300);
            UUID id = ctx.computeOnClient(mc -> app.duels().lifecycle().snapshot().matchId());
            ctx.waitFor(mc -> app.matchModules().recording().active()
                && app.matchModules().recording().capturedTrack(mc.player.getUUID()).isPresent(), 600);
            say(world, "P3 CONFLICT START");
            ctx.waitFor(mc -> app.duels().lifecycle().snapshot().roundActive(), 300);
            ctx.waitTicks(40);

            // Exactly one real SYSTEM packet matches equally prioritized WIN and LOSS rules.
            say(world, "P3 CONFLICT ROUND END");
            ctx.waitFor(mc -> events.stream().anyMatch(e -> e.kind() == LifecycleEvent.Kind.CONFLICT), 300);
            MatchSnapshot conflicted = ctx.computeOnClient(mc -> app.duels().lifecycle().snapshot());
            LifecycleEvent conflict = ctx.computeOnClient(mc -> events.stream()
                .filter(e -> e.kind() == LifecycleEvent.Kind.CONFLICT).findFirst().orElseThrow());
            check(id.equals(conflicted.matchId()) && conflicted.active() && conflicted.roundActive(), "Conflict ended or replaced the active match/round");
            check(conflicted.partial() && conflicted.outcome() == LifecycleEvent.Outcome.UNKNOWN, "Conflict invented a result or full logical coverage");
            check(!conflicted.explanation().isBlank(), "Conflict has no public diagnostic explanation");
            check(conflict.reason() == LifecycleEvent.EndReason.PROFILE_CONFLICT
                && conflict.evidence().source() == LifecycleEvent.Source.SYSTEM
                && Math.abs(conflict.evidence().confidence() - LOW_CONFIDENCE) < .00001f, "Conflict lost the actual source or configured low confidence");
            check(ctx.computeOnClient(mc -> events.stream().noneMatch(e -> e.kind() == LifecycleEvent.Kind.ROUND_END
                || e.kind() == LifecycleEvent.Kind.MATCH_END)), "Conflicting input selected a convenient terminal rule");
            result.put("capturedConflictSnapshot", conflicted);
            result.put("capturedConflict", conflict);

            say(world, "P3 CONFLICT RELIABLE END");
            ctx.waitFor(mc -> !app.duels().lifecycle().snapshot().active(), 300);
            settled(ctx);
            MatchSummary summary = ctx.computeOnClient(mc -> app.matchModules().lastSummary()
                .filter(s -> id.equals(s.matchId())).orElseThrow());
            MatchManifest manifest = ctx.computeOnClient(mc -> app.matchModules().manifest(id).orElseThrow());
            ReplayRecordingController.ClosedSegment segment = ctx.computeOnClient(mc -> app.matchModules().recording().lastClosed()
                .filter(s -> id.equals(s.context().logicalMatchId())).orElseThrow());
            check(summary.partial() && manifest.partial(), "Conflict disappeared from final logical partial coverage");
            check(summary.outcome() == Outcome.WIN, "Reliable final input failed to resolve the final outcome");
            check(segment.captureResult().status() == CaptureStatus.READY, "Logical partial status incorrectly prevented a physical READY journal");
            var archived = summary.archive().events().stream().filter(e -> e.data() instanceof Boundary b
                && b.kind() == BoundaryKind.CONFLICT).findFirst().orElseThrow();
            check(archived.stamp().equals(conflict.stamp()), "Archive conflict changed shared timeline identity");
            Path replayRoot = ctx.computeOnClient(mc -> mc.gameDirectory.toPath().resolve("expertpvp/replays/temp"));
            check(manifest.segments().size() == 1, "Short conflict fixture unexpectedly rotated files");
            Path journalPath = replayRoot.resolve(manifest.segments().getFirst().fileName());
            try (var journal = new ReplayP2Journal(journalPath)) {
                check(journal.reader.status() == EprjJournalReader.Status.READY, "Reopened journal is not complete/verified");
                var encoded = journal.events.stream().filter(e -> e.event() instanceof EprjModel.MatchRoundEvent m
                    && m.signal() == EprjModel.MatchSignal.CONFLICT).findFirst().orElseThrow();
                var boundary = (EprjModel.MatchRoundEvent) encoded.event();
                check(boundary.matchId().equals(id) && boundary.source() == EprjModel.SignalSource.SYSTEM
                    && Math.abs(boundary.confidence() - LOW_CONFIDENCE) < .00001f, "EPRJ conflict lost identity, source or confidence");
                check(encoded.stamp().eventSeq() == conflict.stamp().eventSeq()
                    && encoded.stamp().timeUs() == conflict.stamp().timeUs()
                    && encoded.stamp().clientTickSeq() == conflict.stamp().clientTickSeq(), "EPRJ conflict changed shared ID/time/tick");
                result.put("reopenedConflict", encoded);
                result.put("reopenedTelemetry", journal.reader.telemetry());
            }
            copy(journalPath, "journals/" + journalPath.getFileName());
            var stored = ctx.computeOnClient(mc -> app.matchModules().lastStoredSummary()
                .filter(s -> id.equals(s.matchId())).orElseThrow());
            Path combatRoot = ctx.computeOnClient(mc -> mc.gameDirectory.toPath().resolve("expertpvp/combat"));
            copy(combatRoot.resolve(stored.fileName()), "stored-statistics/" + stored.fileName());
            Files.createDirectories(out.resolve("manifests"));
            Files.writeString(out.resolve("manifests/" + id + ".json"), JSON.toJson(manifest));
            Files.writeString(out.resolve("native-lifecycle.json"), JSON.toJson(events));
            result.put("summary", summary);
            result.put("manifest", manifest);
            result.put("physicalStatus", segment.captureResult().status());

            // The displayed diagnostics are the captured public state/evidence, not invented status text.
            var statuses = new LinkedHashMap<String, String>();
            statuses.put("CONFLICT", conflicted.explanation());
            statuses.put("LOW confidence", String.format(Locale.ROOT, "%.2f · %s · rule=%s",
                conflict.evidence().confidence(), conflict.evidence().source(), conflict.evidence().ruleId()));
            statuses.put("After reliable end", "WIN · logical PARTIAL · physical READY");
            var screen = ctx.computeOnClient(mc -> {
                var created = new ReplayP3EvidenceScreen(summary, summary::moments, () -> statuses,
                    marker -> { throw new AssertionError("No navigation action requested by MATCH-11"); },
                    (marker, note) -> { throw new AssertionError("No note edit requested by MATCH-11"); },
                    note -> { throw new AssertionError("No note deletion requested by MATCH-11"); });
                created.datasetLabel("Native SYSTEM QA profile · captured conflict + confidence · P3 diagnostic");
                mc.setScreen(created);
                return created;
            });
            try {
                ctx.waitTicks(4);
                shot(ctx, "conflict-low-confidence-actual-summary");
                check(screen.error().isBlank(), "Diagnostic UI failed: " + screen.error());
            } finally {
                ctx.runOnClient(mc -> mc.setScreen(null));
            }
            result.put("status", "PASS");
        } catch (Throwable failure) {
            result.put("status", "FAIL");
            result.put("reason", failure.toString());
            var stack = new java.io.StringWriter();
            failure.printStackTrace(new java.io.PrintWriter(stack));
            result.put("stack", stack.toString());
        } finally {
            try {
                ctx.runOnClient(mc -> {
                    mc.setScreen(null);
                    if (app.duels().lifecycle().snapshot().active()) app.duels().lifecycle().manualFinish(LifecycleEvent.Outcome.UNKNOWN);
                });
                settings(ctx, false, false);
                settled(ctx);
            } catch (Throwable failure) { result.put("cleanupFailure", failure.toString()); result.put("status", "FAIL"); }
            if (subscription != null) {
                AutoCloseable closing = subscription;
                try { ctx.runOnClient(mc -> { try { closing.close(); } catch (Exception failure) { throw new IllegalStateException(failure); } }); }
                catch (Throwable failure) { result.put("subscriptionCleanup", failure.toString()); result.put("status", "FAIL"); }
            }
            if (world != null) world.close();
            result.put("finishedUtc", Instant.now().toString());
            save();
        }
        check("PASS".equals(result.get("status")), "Additional MATCH-11 native proof failed: " + out.resolve("results.json"));
    }

    private void setup(ClientGameTestContext ctx, TestSingleplayerContext world) {
        world.getServer().runCommand("gamemode creative @a");
        world.getServer().runOnServer(server -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            for (int x = -4; x <= 4; x++) for (int z = -4; z <= 4; z++)
                player.level().setBlock(new BlockPos(x, 69, z), Blocks.SMOOTH_STONE.defaultBlockState(), 3);
            player.connection.teleport(.5, 70, .5, 0, -35);
        });
        ctx.waitFor(mc -> mc.player != null && Math.abs(mc.player.getY() - 70) < .1, 500);
        world.getClientWorld().waitForChunksRender();
        ctx.waitTicks(4);
    }

    private void configure(ClientGameTestContext ctx) {
        ctx.runOnClient(mc -> {
            var profiles = new DuelProfiles();
            var p = new ServerDuelProfile();
            p.id = "expertpvp-p3-conflict-qa";
            p.name = "Native conflict and low confidence QA";
            p.profileVersion = 42;
            p.addresses.add("qa-conflict.invalid");
            p.notification.sound = false;
            p.notification.visual = false;
            p.notification.rounds = false;
            rule(p, "accept", DuelEvent.Role.MATCH_ACCEPTED, "P3 CONFLICT ACCEPTED", LifecycleEvent.Outcome.UNKNOWN, 1).startsNewMatch = true;
            rule(p, "start", DuelEvent.Role.MATCH_START, "P3 CONFLICT START", LifecycleEvent.Outcome.UNKNOWN, 1);
            rule(p, "ambiguous-win", DuelEvent.Role.ROUND_END, "P3 CONFLICT ROUND END", LifecycleEvent.Outcome.WIN, LOW_CONFIDENCE);
            rule(p, "ambiguous-loss", DuelEvent.Role.ROUND_END, "P3 CONFLICT ROUND END", LifecycleEvent.Outcome.LOSS, LOW_CONFIDENCE);
            rule(p, "reliable-end", DuelEvent.Role.MATCH_END, "P3 CONFLICT RELIABLE END", LifecycleEvent.Outcome.WIN, 1);
            profiles.servers.add(p);
            app.duels().configure(profiles);
            app.duels().lifecycle().connect("qa-conflict.invalid", mc.player.getUUID(), mc.player.getName().getString());
            app.duels().lifecycle().participants(List.of(new LifecycleEvent.Participant(mc.player.getUUID(), mc.player.getName().getString())));
        });
    }

    private static ServerDuelProfile.Rule rule(ServerDuelProfile profile, String id, DuelEvent.Role role,
                                                String text, LifecycleEvent.Outcome outcome, float confidence) {
        var rule = new ServerDuelProfile.Rule(DuelEvent.Source.SYSTEM, role, text, ServerDuelProfile.Match.EXACT);
        rule.id = id;
        rule.priority = 10;
        rule.confidence = confidence;
        rule.outcome = outcome;
        profile.rules.add(rule);
        return rule;
    }

    private static void say(TestSingleplayerContext world, String text) {
        world.getServer().runOnServer(server -> server.getPlayerList().getPlayers().getFirst().connection
            .send(new ClientboundSystemChatPacket(Component.literal(text), false)));
    }

    private void settings(ClientGameTestContext ctx, boolean analytics, boolean recording) throws Exception {
        CompletableFuture<Void> future = ctx.computeOnClient(mc -> {
            var next = app.moduleSettings().get();
            next.analyticsEnabled = analytics;
            next.recordingEnabled = recording;
            next.autoOpenReview = false;
            var saved = app.moduleSettings().apply(next);
            app.matchModules().applySettings(next);
            return saved;
        });
        ctx.waitFor(mc -> future.isDone(), 400);
        future.get(1, TimeUnit.SECONDS);
    }

    private void settled(ClientGameTestContext ctx) {
        ctx.waitFor(mc -> !app.matchModules().recording().busy()
            && app.matchModules().diagnostics().summariesPending() == 0
            && app.matchModules().diagnostics().segmentsPending() == 0, 600);
        check(ctx.computeOnClient(mc -> app.matchModules().diagnostics().lastError().isBlank()),
            "Module routing error: " + ctx.computeOnClient(mc -> app.matchModules().diagnostics().lastError()));
    }

    private static String sha(Path file) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        try (var stream = Files.newInputStream(file)) {
            byte[] buffer = new byte[65536];
            int count;
            while ((count = stream.read(buffer)) != -1) digest.update(buffer, 0, count);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private void copy(Path source, String relative) throws Exception {
        String before = sha(source);
        Path destination = out.resolve(relative);
        Files.createDirectories(destination.getParent());
        Files.copy(source, destination, StandardCopyOption.REPLACE_EXISTING);
        check(before.equals(sha(source)) && before.equals(sha(destination)), "Source changed during portable evidence copy");
        hashes.add(Map.of("file", relative, "bytes", Files.size(destination), "sha256", before, "sourceUnchanged", true));
    }

    private void shot(ClientGameTestContext ctx, String name) throws Exception {
        long begin = System.nanoTime();
        Path source = ctx.takeScreenshot("replay-p3-conflict-" + name);
        long end = System.nanoTime();
        Path destination = out.resolve("screenshots/" + name + ".png");
        Files.createDirectories(destination.getParent());
        Files.copy(source, destination, StandardCopyOption.REPLACE_EXISTING);
        frames.add(Map.of("file", "screenshots/" + name + ".png",
            "captureBeginMonotonicNs", begin, "captureEndMonotonicNs", end));
    }

    private void save() {
        try {
            Files.createDirectories(out);
            Files.writeString(out.resolve("results.json"), JSON.toJson(result));
            Files.writeString(out.resolve("frame-times.json"), JSON.toJson(frames));
        } catch (Exception failure) { throw new IllegalStateException(failure); }
    }
}
