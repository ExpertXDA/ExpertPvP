package dev.expertpvp.replay.independent;

import com.google.gson.GsonBuilder;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.SceneSnapshot;
import dev.expertpvp.replay.playback.SeekEngine;
import dev.expertpvp.replay.storage.ByteBudget;
import dev.expertpvp.replay.storage.EprjException;
import dev.expertpvp.replay.storage.EprjJournalReader;
import dev.expertpvp.replay.storage.EprjLimits;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class IndependentJournalSeekTest {
    @TempDir Path temporary;
    private static final SectionPos NEGATIVE = new SectionPos(-2, -1, 3);
    private static final TrackRef PLAYER = new TrackRef(8, 1);

    @Test void format08_undeclaredGlobalBlockStateIdCannotBePublishedAsKnown() throws Exception {
        Path file = temporary.resolve("hostile-unknown-block.eprj");
        Files.write(file, IndependentGoldenVectors.bytes(IndependentGoldenVectors.UNKNOWN_BLOCK_HOSTILE));
        try (var reader = new EprjJournalReader(file, EprjLimits.DEFAULT)) {
            assertNotEquals("READY", reader.status().toString());
            assertEquals(0, reader.seekIndex().size(), "A page with undeclared global id4 precedes all valid checkpoints");
        } catch (EprjException expectedRejection) {
            System.out.println("Independent unknown global block id rejection: " + expectedRejection.code());
        }
    }

    @Test void format02_12_hostileCheckpointsCannotEraseGapOrMoveEventsBehindSnapshotTime() throws Exception {
        for (String[] specimen : List.of(
                new String[]{"known-after-gap", IndependentGoldenVectors.GAP_KNOWN_HOSTILE},
                new String[]{"omitted-gap-history", IndependentGoldenVectors.GAP_OMITTED_HOSTILE},
                new String[]{"event-before-checkpoint-watermark", IndependentGoldenVectors.WATERMARK_HOSTILE})) {
            Path file = temporary.resolve(specimen[0] + ".eprj");
            Files.write(file, IndependentGoldenVectors.bytes(specimen[1]));
            try (var reader = new EprjJournalReader(file, EprjLimits.DEFAULT)) {
                assertNotEquals("READY", reader.status().toString(), specimen[0]);
                if (!specimen[0].contains("watermark"))
                    assertTrue(reader.seekIndex().size() <= 1, "Invalid GAP checkpoint must not enter the verified seek index");
            } catch (EprjException expectedRejection) {
                System.out.println("Independent hostile checkpoint " + specimen[0] + ": " + expectedRejection.code());
            }
        }
    }

    @Test @Timeout(30) void format10_11_12_independentMixedJournalSeeksMatchLiteralQueriesAfterSidecarRemoval() throws Exception {
        Path journal = temporary.resolve("mixed-state.eprj");
        Path sidecar = temporary.resolve("mixed-state.idx");
        Files.write(journal, IndependentGoldenVectors.bytes(IndependentGoldenVectors.MIXED_JOURNAL));
        Files.writeString(sidecar, "Hostile stale derivative index: ignore this content and rebuild from verified journal offsets");
        Map<Integer, String> expectedHashes = new LinkedHashMap<>();
        List<Map<String, Object>> observations = new ArrayList<>();
        ByteBudget budget = new ByteBudget(EprjLimits.DEFAULT.managedBytes());
        for (int phase = 0; phase < 2; phase++) {
            if (phase == 1) Files.delete(sidecar);
            try (var reader = new EprjJournalReader(journal, EprjLimits.DEFAULT, budget)) {
                assertEquals("READY", reader.status().toString());
                assertEquals(18, reader.frameCount());
                assertEquals(2, reader.seekIndex().size());
                for (int selected : new int[]{1, 3, 6, 8, 12, 6, 3, 1, 8, 12}) {
                    Stamp target = target(selected);
                    long epoch = selected == 12 ? 2 : 1;
                    try (var source = reader.openSession(); var engine = new SeekEngine(source, reader.seekIndex())) {
                        var result = engine.execute(engine.begin(target, epoch));
                        assertTrue(result.published());
                        assertFalse(result.cancelled());
                        verifyLiteralQueries(selected, result.scene());
                        String hash = result.scene().canonicalHash();
                        if (expectedHashes.containsKey(selected)) assertEquals(expectedHashes.get(selected), hash, "Selected scene depends on seek path or stale .idx");
                        else expectedHashes.put(selected, hash);
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("phase", phase == 0 ? "stale-sidecar-present" : "sidecar-deleted-index-rebuilt-from-journal");
                        row.put("target", List.of(target.timeUs(), target.eventSeq(), target.clientTickSeq()));
                        row.put("actualSceneHash", hash);
                        row.put("literalQueries", "PASS");
                        row.put("replayedEvents", result.replayedEvents());
                        row.put("managedBytesWithCandidateLease", budget.used());
                        observations.add(row);
                    }
                    assertTrue(budget.used() <= EprjLimits.DEFAULT.managedBytes());
                }
            }
            assertEquals(0, budget.used(), "Closing reader releases index/cache/candidate reservations");
        }
        Path out = Path.of(System.getProperty("expertpvp.independentOut", "build/test-evidence/p1-independent"));
        Files.createDirectories(out);
        Files.writeString(out.resolve("independent-seek-queries.json"), new GsonBuilder().setPrettyPrinting().create().toJson(Map.of(
                "scope", "Independent Python-authored full journal; literal cell/track/epoch queries plus repeated target hashes; derived in-memory index rebuilt from verified journal",
                "fixtureSha256", IndependentGoldenVectors.MIXED_JOURNAL_SHA256, "queries", observations,
                "managedPeakBytes", budget.peak(), "managedBytesAfterClose", budget.used())));
    }

    private static Stamp target(int selected) {
        return switch (selected) {
            case 1 -> new Stamp(1, 2, 1);
            case 3 -> new Stamp(3, 5, 3);
            case 6 -> new Stamp(6, 7, 6);
            case 8 -> new Stamp(8, 8, 8);
            case 12 -> new Stamp(12, 9, 12);
            default -> throw new AssertionError("Unknown independent query target");
        };
    }

    private static void verifyLiteralQueries(int selected, SceneSnapshot scene) {
        assertEquals(target(selected), scene.stamp());
        if (selected == 12) {
            assertEquals(2, scene.epoch().epochId());
            assertEquals("minecraft:the_nether", scene.epoch().dimensionKey());
            assertEquals(4L, scene.roundId());
            assertTrue(scene.sections().isEmpty());
            assertTrue(scene.entities().isEmpty());
            assertEquals(1, scene.gaps().size(), "Epoch change preserves historical quality evidence");
            return;
        }
        assertEquals(1, scene.epoch().epochId());
        assertEquals(-32, scene.epoch().originX());
        assertEquals(-16, scene.epoch().originY());
        assertEquals(48, scene.epoch().originZ());
        assertEquals(3L, scene.roundId());
        var root = scene.sections().get(NEGATIVE);
        assertNotNull(root);
        if (selected < 5) {
            assertEquals(selected == 1 ? 3 : 2, root.cells().stateAt(0));
            assertEquals(1, root.cells().stateAt(63));
            assertTrue(root.cells().knownAt(63));
            assertEquals(0, root.cells().stateAt(64));
            assertFalse(root.cells().knownAt(64));
            assertEquals(4, root.cells().stateAt(4095));
            assertTrue(scene.gaps().isEmpty());
        } else {
            long knownCells = 0;
            for (int cell = 0; cell < 4096; cell++) if (root.cells().knownAt(cell)) knownCells++;
            assertEquals(1, knownCells, "Checkpoint after GAP must retain only observed cell17");
            assertTrue(root.cells().knownAt(17));
            assertEquals(2, root.cells().stateAt(17));
            assertFalse(root.cells().knownAt(18));
            assertEquals(Coverage.UNKNOWN, root.assignment().coverage());
            assertEquals(1, scene.gaps().size());
        }
        if (selected == 1) assertTrue(scene.entities().isEmpty());
        else {
            assertEquals(1, scene.entities().size());
            var player = scene.entities().get(PLAYER);
            assertNotNull(player);
            assertEquals(Pose.STANDING, player.fields().pose());
            if (selected == 8) {
                assertEquals(new AbsolutePose(1.5, 2, 3.5, 40000, 12, 1234, 2345), player.absolutePose());
                assertNull(player.fields().position());
                assertEquals(8, player.teleportEventSeq());
            } else {
                assertEquals(new Position(0, 4096, 0), player.fields().position());
                assertEquals(new Rotation(16384, 100), player.fields().rotation());
                assertEquals(new BodyHead(1000, 2000), player.fields().bodyHead());
                assertNull(player.absolutePose());
            }
        }
    }
}
