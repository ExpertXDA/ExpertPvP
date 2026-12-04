package dev.expertpvp.replay.independent.capture;

import dev.expertpvp.replay.capture.*;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.EprjJournalReader;
import dev.expertpvp.replay.storage.EprjLimits;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static dev.expertpvp.replay.independent.capture.CaptureTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

final class IndependentCaptureBoundariesTest {
    @TempDir Path temporary;

    @Test @Timeout(20) void block08_sameSourceObjectReplacementCancelsOldBuilderAndRejectsOldReference() throws Exception {
        AtomicLong clock = new AtomicLong();
        CaptureCoordinator capture = new CaptureCoordinator(settings(128, 2048, 8L * 1024 * 1024), clock::get, FrameSink.JOURNAL);
        capture.start(request(temporary.resolve("same-object-replacement.eprj"))).get(10, TimeUnit.SECONDS);
        try {
            Map<String, Integer> ids = dictionary(capture);
            MutableSource source = new MutableSource(ids.get("stone"));
            clock.set(50_000_000L); capture.beginTick(1);
            SectionRef old = capture.acquireSection(NEGATIVE, source); source.current = old;
            capture.endTick();
            assertEquals(128, source.reads);
            clock.set(100_000_000L); capture.beginTick(2);
            Arrays.fill(source.cells, ids.get("glass"));
            source.current = null;
            SectionRef replacement = capture.replaceSection(NEGATIVE, source); source.current = replacement;
            assertEquals(old.epochId(), replacement.epochId());
            assertTrue(replacement.incarnationId() > old.incarnationId());
            assertFalse(capture.blockCommit(old, 0, ids.get("stone"), ids.get("obsidian"), Provenance.CLIENT_OBSERVED));
            capture.endTick();
            for (int tick = 3; tick <= 33; tick++) tick(capture, clock, tick);
            var result = finish(capture);
            assertEquals(4224, source.reads, "The cancelled128-cell prefix is never published as a mixed baseline");
            assertTrue(result.telemetry().replacements() >= 1);
            scene(result.journal(), null, snapshot -> {
                var root = snapshot.sections().get(NEGATIVE);
                assertEquals(replacement.incarnationId(), root.assignment().incarnationId());
                for (int cell = 0; cell < 4096; cell++) {
                    assertTrue(root.cells().knownAt(cell));
                    assertEquals(ids.get("glass").intValue(), root.cells().stateAt(cell));
                }
            });
        } finally { if (capture.active()) finish(capture); }
    }

    @Test @Timeout(20) void block10_metadataOnlyLightAndBiomeUpdateDoesNotRecopyCellsOrChangeIncarnation() throws Exception {
        AtomicLong clock = new AtomicLong();
        CaptureCoordinator capture = new CaptureCoordinator(settings(4096, 2048, 8L * 1024 * 1024), clock::get, FrameSink.JOURNAL);
        capture.start(request(temporary.resolve("light-biome-update.eprj"))).get(10, TimeUnit.SECONDS);
        try {
            int stone = dictionary(capture).get("stone");
            MutableSource source = new MutableSource(stone);
            clock.set(50_000_000L); capture.beginTick(1);
            SectionRef ref = capture.acquireSection(NEGATIVE, source); source.current = ref;
            capture.endTick();
            byte[] block = new byte[2048], sky = new byte[2048], biomes = new byte[8];
            for (int index = 0; index < 2048; index++) { block[index] = (byte) index; sky[index] = (byte) (index ^ 0x5A); }
            Arrays.fill(biomes, (byte) 0xAA);
            source.auxiliary = new CaptureAux(new Bytes(block), new Bytes(sky),
                    new BiomeData(List.of("minecraft:plains", "minecraft:desert"), 1, new Bytes(biomes)), List.of(), 0);
            clock.set(100_000_000L); capture.beginTick(2);
            capture.auxChanged(ref);
            capture.auxChanged(ref); // Coalesced within the same tick.
            capture.endTick();
            var result = finish(capture);
            assertEquals(4096, source.reads);
            assertEquals(0, result.telemetry().replacements());
            scene(result.journal(), null, snapshot -> {
                var root = snapshot.sections().get(NEGATIVE);
                assertEquals(ref.incarnationId(), root.assignment().incarnationId());
                assertArrayEquals(block, root.sourcePage().blockLight().array());
                assertArrayEquals(sky, root.sourcePage().skyLight().array());
                var observed = root.sourcePage().biome();
                assertNotNull(observed);
                byte[] packed = observed.packed().array();
                for (int cell = 0; cell < 64; cell++) {
                    int paletteIndex = 0;
                    for (int bit = 0; bit < observed.bits(); bit++) {
                        int offset = cell * observed.bits() + bit;
                        if ((packed[offset / 8] & (1 << (offset % 8))) != 0) paletteIndex |= 1 << bit;
                    }
                    assertEquals((cell & 1) == 0 ? "minecraft:plains" : "minecraft:desert", observed.palette().get(paletteIndex));
                }
                assertEquals(0, root.assignment().fidelityMask() & (Fidelity.MISSING_BLOCK_LIGHT.bit() | Fidelity.MISSING_SKY_LIGHT.bit() | Fidelity.MISSING_BIOME.bit()));
            });
        } finally { if (capture.active()) finish(capture); }
    }

    @Test @Timeout(20) void block14_event2049CreatesActualGapAndIncompletePartWithoutReadyCatalog() throws Exception {
        AtomicLong clock = new AtomicLong();
        CaptureCoordinator capture = new CaptureCoordinator(settings(4096, 2048, 8L * 1024 * 1024), clock::get, FrameSink.JOURNAL);
        capture.start(request(temporary.resolve("event-overflow.eprj"))).get(10, TimeUnit.SECONDS);
        try {
            Map<String, Integer> ids = dictionary(capture);
            MutableSource source = new MutableSource(ids.get("stone"));
            clock.set(50_000_000L); capture.beginTick(1);
            SectionRef ref = capture.acquireSection(NEGATIVE, source); source.current = ref;
            capture.endTick();
            clock.set(100_000_000L); capture.beginTick(2);
            int accepted = 0;
            for (int index = 0; index < 2049; index++) {
                int before = source.cells[0], after = before == ids.get("stone") ? ids.get("obsidian") : ids.get("stone");
                source.cells[0] = after;
                if (capture.blockCommit(ref, 0, before, after, Provenance.CLIENT_OBSERVED)) accepted++;
            }
            capture.endTick();
            assertEquals(2048, accepted);
            var result = finish(capture);
            assertNotEquals("READY", result.status().toString());
            assertNotNull(result.reason());
            assertFalse(result.reason().isBlank());
            assertNotNull(result.part());
            assertTrue(Files.isRegularFile(result.part()));
            if (result.manifest() != null && Files.exists(result.manifest()))
                assertFalse(Files.readString(result.manifest()).contains("\"READY\""));
            boolean foundGap = false;
            try (var reader = new EprjJournalReader(result.part(), EprjLimits.DEFAULT)) {
                assertNotEquals("READY", reader.status().toString());
                for (int frame = 0; frame < reader.frameCount(); frame++) {
                    if (reader.readFrame(frame).payload() instanceof EventBatch events) for (TimedEvent event : events.events())
                        if (event.event() instanceof GapEvent gap && gap.reason() == Reason.EVENT_OVERFLOW) foundGap = true;
                }
            }
            assertTrue(foundGap, "Overflow cannot disappear behind a successful-looking valid prefix");
        } finally { if (capture.active()) finish(capture); }
    }
}
