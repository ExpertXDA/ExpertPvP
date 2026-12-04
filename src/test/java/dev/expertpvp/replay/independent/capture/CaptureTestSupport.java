package dev.expertpvp.replay.independent.capture;

import dev.expertpvp.replay.capture.*;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.SceneSnapshot;
import dev.expertpvp.replay.playback.SeekEngine;
import dev.expertpvp.replay.storage.EprjJournalReader;
import dev.expertpvp.replay.storage.EprjLimits;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

final class CaptureTestSupport {
    static final SectionPos NEGATIVE = new SectionPos(-2, -1, 3);
    private CaptureTestSupport() { }

    static StartRequest request(Path target) {
        String metadata = "{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],"
                + "\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,"
                + "\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}";
        return new StartRequest(target, new Header(UUID.nameUUIDFromBytes(target.getFileName().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                0, 774, 1), new Meta(metadata), new EpochSpec("minecraft:overworld", -32, -16, 48, Reason.MATCH_START, 1L));
    }

    static CaptureSettings settings(int cells, int events, long queueBytes) {
        return new CaptureSettings(cells, events, Long.MAX_VALUE / 4, 64, 512, 64, 16, queueBytes,
                2_000_000, EprjLimits.DEFAULT);
    }

    static void tick(CaptureCoordinator capture, AtomicLong clock, long tick) {
        clock.set(tick * 50_000_000L);
        capture.beginTick(tick);
        capture.endTick();
    }

    static CaptureResult finish(CaptureCoordinator capture) throws Exception {
        return capture.finish(Reason.MANUAL).get(10, TimeUnit.SECONDS);
    }

    @FunctionalInterface interface SceneCheck { void inspect(SceneSnapshot snapshot) throws Exception; }

    static void scene(Path journal, Stamp selected, SceneCheck check) throws Exception {
        try (var reader = new EprjJournalReader(journal, EprjLimits.DEFAULT)) {
            Stamp target = selected;
            if (target == null) {
                target = new Stamp(0, 0, 0);
                for (int index = 0; index < reader.frameCount(); index++) {
                    Frame frame = reader.readFrame(index);
                    if (frame.payload() instanceof EventBatch events) for (TimedEvent event : events.events())
                        if (event.stamp().compareTo(target) > 0) target = event.stamp();
                    if (frame.payload() instanceof Checkpoint checkpoint && checkpoint.stamp().compareTo(target) > 0)
                        target = checkpoint.stamp();
                }
            }
            try (var source = reader.openSession(); var engine = new SeekEngine(source, reader.seekIndex())) {
                var result = engine.execute(engine.begin(target, null));
                assertTrue(result.published());
                check.inspect(result.scene());
            }
        }
    }

    static final class MutableSource implements SectionSource {
        final int[] cells = new int[4096];
        final Thread owner = Thread.currentThread();
        final Set<String> readerThreads = new LinkedHashSet<>();
        SectionRef current;
        boolean alive = true;
        int reads;
        CaptureAux auxiliary = CaptureAux.UNKNOWN;

        MutableSource(int state) { Arrays.fill(cells, state); }
        private void owner() {
            if (Thread.currentThread() != owner) throw new AssertionError("Worker illegally read a live source: " + Thread.currentThread().getName());
            readerThreads.add(Thread.currentThread().getName());
        }
        @Override public int readCell(SectionRef section, int localIndex) { owner(); reads++; return cells[localIndex]; }
        @Override public CaptureAux snapshotAux(SectionRef section) { owner(); return auxiliary; }
        @Override public boolean current(SectionRef section) { owner(); return alive && (current == null || current.equals(section)); }
    }

    static Map<String, Integer> dictionary(CaptureCoordinator capture) {
        return Map.of("air", capture.blockState("minecraft:air", Map.of()),
                "stone", capture.blockState("minecraft:stone", Map.of()),
                "obsidian", capture.blockState("minecraft:obsidian", Map.of()),
                "glass", capture.blockState("minecraft:glass", Map.of()));
    }
}
