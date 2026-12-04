package dev.expertpvp.replay.independent.capture;

import dev.expertpvp.replay.capture.*;
import dev.expertpvp.replay.model.EprjModel.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static dev.expertpvp.replay.independent.capture.CaptureTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

final class IndependentCaptureBuilderTest {
    @TempDir Path temporary;

    @Test @Timeout(20) void block02_03_04_copiedAndUncopiedCellCommitsNormalizeBeforeFreezeAndRemainPartialEarlier() throws Exception {
        AtomicLong clock = new AtomicLong();
        CaptureCoordinator capture = new CaptureCoordinator(settings(128, 2048, 8L * 1024 * 1024), clock::get, FrameSink.JOURNAL);
        capture.start(request(temporary.resolve("cooperative-normalization.eprj"))).get(10, TimeUnit.SECONDS);
        try {
            Map<String, Integer> ids = dictionary(capture);
            MutableSource source = new MutableSource(ids.get("stone"));
            clock.set(50_000_000L); capture.beginTick(1);
            SectionRef ref = capture.acquireSection(NEGATIVE, source); source.current = ref;
            capture.endTick();
            assertEquals(128, source.reads);
            assertEquals(0, capture.telemetry().frozenSections());
            clock.set(100_000_000L); capture.beginTick(2);
            source.cells[0] = ids.get("obsidian");
            assertTrue(capture.blockCommit(ref, 0, ids.get("stone"), ids.get("obsidian"), Provenance.CLIENT_OBSERVED));
            source.cells[4000] = ids.get("glass");
            assertTrue(capture.blockCommit(ref, 4000, ids.get("stone"), ids.get("glass"), Provenance.CLIENT_OBSERVED));
            CaptureContext early = capture.context();
            capture.endTick();
            for (int tick = 3; tick <= 32; tick++) tick(capture, clock, tick);
            assertEquals(1, capture.telemetry().frozenSections());
            assertEquals(4096, source.reads);
            assertTrue(capture.telemetry().maxCellsCopiedPerTick() <= 128);
            var result = finish(capture);
            assertNotNull(result.journal());
            scene(result.journal(), new Stamp(early.timeUs(), early.eventSeq(), early.clientTickSeq()), snapshot -> {
                var root = snapshot.sections().get(NEGATIVE);
                assertNotNull(root);
                assertEquals(Coverage.UNKNOWN, root.assignment().coverage());
                assertTrue(root.cells().knownAt(0));
                assertEquals(ids.get("obsidian").intValue(), root.cells().stateAt(0));
                assertFalse(root.cells().knownAt(1), "Unfinished baseline cannot pretend the rest is known");
            });
            // A stopped live source can change. The worker must retain its frozen immutable values.
            source.cells[0] = ids.get("air");
            source.cells[4000] = ids.get("air");
            scene(result.journal(), null, snapshot -> {
                var root = snapshot.sections().get(NEGATIVE);
                assertEquals(ids.get("obsidian").intValue(), root.cells().stateAt(0));
                assertEquals(ids.get("glass").intValue(), root.cells().stateAt(4000));
                assertEquals(ids.get("stone").intValue(), root.cells().stateAt(1));
                for (int cell = 0; cell < 4096; cell++) assertTrue(root.cells().knownAt(cell));
                assertTrue(root.assignment().coverageStart() > early.timeUs(), "Freeze cannot backdate full coverage");
            });
            assertEquals(java.util.Set.of(Thread.currentThread().getName()), source.readerThreads);
        } finally {
            if (capture.active()) finish(capture);
        }
    }

    @Test @Timeout(20) void block01_hard8192CellBudgetIsSharedAcrossSections() throws Exception {
        AtomicLong clock = new AtomicLong();
        CaptureCoordinator capture = new CaptureCoordinator(settings(8192, 2048, 8L * 1024 * 1024), clock::get, FrameSink.JOURNAL);
        capture.start(request(temporary.resolve("global-copy-budget.eprj"))).get(10, TimeUnit.SECONDS);
        try {
            int stone = dictionary(capture).get("stone");
            MutableSource[] sources = {new MutableSource(stone), new MutableSource(stone), new MutableSource(stone)};
            clock.set(50_000_000L); capture.beginTick(1);
            for (int index = 0; index < sources.length; index++) {
                SectionRef ref = capture.acquireSection(new SectionPos(-2 + index, -1, 3), sources[index]);
                sources[index].current = ref;
            }
            capture.endTick();
            assertEquals(8192, java.util.Arrays.stream(sources).mapToInt(source -> source.reads).sum());
            assertEquals(2, capture.telemetry().frozenSections());
            tick(capture, clock, 2);
            assertEquals(12288, java.util.Arrays.stream(sources).mapToInt(source -> source.reads).sum());
            assertTrue(capture.telemetry().maxCellsCopiedPerTick() <= 8192);
            assertEquals(3, capture.telemetry().frozenSections());
            assertEquals(3, capture.telemetry().registeredSections());
            finish(capture);
        } finally { if (capture.active()) finish(capture); }
    }

    @Test @Timeout(20) void block06_07_sameTickCommitsPreserveBothEventsAndNoopAddsNone() throws Exception {
        AtomicLong clock = new AtomicLong();
        CaptureCoordinator capture = new CaptureCoordinator(settings(4096, 2048, 8L * 1024 * 1024), clock::get, FrameSink.JOURNAL);
        capture.start(request(temporary.resolve("two-edits-noop.eprj"))).get(10, TimeUnit.SECONDS);
        try {
            Map<String, Integer> ids = dictionary(capture);
            MutableSource source = new MutableSource(ids.get("stone"));
            clock.set(50_000_000L); capture.beginTick(1);
            SectionRef ref = capture.acquireSection(NEGATIVE, source); source.current = ref;
            capture.endTick();
            clock.set(100_000_000L); capture.beginTick(2);
            long before = capture.telemetry().blockEvents();
            assertFalse(capture.blockCommit(ref, 0, ids.get("stone"), ids.get("stone"), Provenance.CLIENT_OBSERVED));
            assertEquals(before, capture.telemetry().blockEvents());
            source.cells[0] = ids.get("air");
            assertTrue(capture.blockCommit(ref, 0, ids.get("stone"), ids.get("air"), Provenance.CLIENT_OBSERVED));
            CaptureContext air = capture.context();
            source.cells[0] = ids.get("obsidian");
            assertTrue(capture.blockCommit(ref, 0, ids.get("air"), ids.get("obsidian"), Provenance.CLIENT_OBSERVED));
            CaptureContext obsidian = capture.context();
            capture.endTick();
            var result = finish(capture);
            assertEquals(air.clientTickSeq(), obsidian.clientTickSeq());
            assertTrue(obsidian.eventSeq() > air.eventSeq());
            assertEquals(before + 2, result.telemetry().blockEvents());
            scene(result.journal(), new Stamp(air.timeUs(), air.eventSeq(), air.clientTickSeq()), snapshot ->
                    assertEquals(ids.get("air").intValue(), snapshot.sections().get(NEGATIVE).cells().stateAt(0)));
            scene(result.journal(), new Stamp(obsidian.timeUs(), obsidian.eventSeq(), obsidian.clientTickSeq()), snapshot ->
                    assertEquals(ids.get("obsidian").intValue(), snapshot.sections().get(NEGATIVE).cells().stateAt(0)));
        } finally { if (capture.active()) finish(capture); }
    }
}
