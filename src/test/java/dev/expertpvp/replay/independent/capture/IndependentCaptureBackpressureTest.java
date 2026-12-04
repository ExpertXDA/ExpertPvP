package dev.expertpvp.replay.independent.capture;

import dev.expertpvp.replay.capture.*;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.EprjJournalReader;
import dev.expertpvp.replay.storage.EprjJournalWriter;
import dev.expertpvp.replay.storage.EprjLimits;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static dev.expertpvp.replay.independent.capture.CaptureTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

final class IndependentCaptureBackpressureTest {
    @TempDir Path temporary;

    @Test @Timeout(30) void block15_defaultEightMiBQueueDoesNotWaitForGatedWriterAndEndsWithExplicitGap() throws Exception {
        AtomicLong clock = new AtomicLong();
        Thread producer = Thread.currentThread();
        CountDownLatch writerEntered = new CountDownLatch(1), releaseWriter = new CountDownLatch(1);
        Set<String> ioThreads = ConcurrentHashMap.newKeySet();
        FrameSink.Factory slow = (request, settings, budget) -> {
            assertNotSame(producer, Thread.currentThread(), "Writer factory performs IO on worker only");
            FrameSink delegate = FrameSink.JOURNAL.open(request, settings, budget);
            return new FrameSink() {
                private void owner() { assertNotSame(producer, Thread.currentThread()); ioThreads.add(Thread.currentThread().getName()); }
                @Override public void append(Frame frame) throws IOException {
                    owner();
                    if (frame.type() == FrameType.SECTION_PAGE && releaseWriter.getCount() != 0) {
                        writerEntered.countDown();
                        try {
                            if (!releaseWriter.await(15, TimeUnit.SECONDS)) throw new IOException("Controlled writer gate timed out");
                        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IOException(interrupted); }
                    }
                    delegate.append(frame);
                }
                @Override public EprjJournalWriter.CommitResult commit(Reason reason) throws IOException { owner(); return delegate.commit(reason); }
                @Override public Path targetPath() { return delegate.targetPath(); }
                @Override public Path partPath() { return delegate.partPath(); }
                @Override public Path manifestPath() { return delegate.manifestPath(); }
                @Override public void close() throws IOException { owner(); delegate.close(); }
            };
        };
        CaptureCoordinator capture = new CaptureCoordinator(settings(4096, 2048, 8L * 1024 * 1024), clock::get, slow);
        capture.start(request(temporary.resolve("gated-writer-overflow.eprj"))).get(10, TimeUnit.SECONDS);
        try {
            int stone = dictionary(capture).get("stone");
            clock.set(50_000_000L); capture.beginTick(1);
            for (int index = 0; index < 512; index++) {
                MutableSource source = new MutableSource(stone);
                // Unique copied light arrays ensure this is a genuine owned-byte queue test, not repeated aliases.
                source.auxiliary = new CaptureAux(new Bytes(new byte[2048]), new Bytes(new byte[2048]),
                        new BiomeData(List.of("minecraft:plains"), 0, Bytes.EMPTY), List.of(), 0);
                SectionRef ref = capture.acquireSection(new SectionPos(index % 16, 0, index / 16), source);
                source.current = ref;
            }
            capture.endTick();
            assertTrue(writerEntered.await(5, TimeUnit.SECONDS));
            long highestQueue = capture.telemetry().queueOwnedBytes();
            for (int tick = 2; tick <= 514 && capture.active(); tick++) {
                tick(capture, clock, tick);
                highestQueue = Math.max(highestQueue, capture.telemetry().queueOwnedBytes());
                assertEquals(1, releaseWriter.getCount(), "Producer returned while disk writer is still gated");
                assertTrue(capture.telemetry().queueOwnedBytes() <= 8L * 1024 * 1024);
            }
            assertFalse(capture.active(), "The actual default8MiB queue must overflow under the controlled blocked writer");
            assertTrue(highestQueue > 7L * 1024 * 1024, "Test must actually exercise the default queue near its ceiling");
            assertTrue(capture.telemetry().queuePeakBytes() <= 8L * 1024 * 1024);
            releaseWriter.countDown();
            CaptureResult result = finish(capture);
            assertNotEquals(CaptureStatus.READY, result.status());
            assertNotNull(result.part());
            assertTrue(Files.isRegularFile(result.part()));
            assertTrue(result.telemetry().workerTerminated());
            assertEquals(0, result.telemetry().managedUsedBytes());
            boolean gapFound = false;
            try (var reader = new EprjJournalReader(result.part(), EprjLimits.DEFAULT)) {
                assertNotEquals("READY", reader.status().toString());
                for (int frame = 0; frame < reader.frameCount(); frame++) {
                    if (reader.readFrame(frame).payload() instanceof EventBatch events) for (TimedEvent event : events.events())
                        if (event.event() instanceof GapEvent gap && gap.reason() == Reason.QUEUE_OVERFLOW) gapFound = true;
                }
            }
            assertTrue(gapFound, "The actual incomplete prefix retains QUEUE_OVERFLOW instead of silent drops");
            assertEquals(1, ioThreads.size(), "One worker owns all writer operations");
            System.out.println("P2 queue stress: peak=" + result.telemetry().queuePeakBytes() + ", managedPeak="
                    + result.telemetry().managedPeakBytes() + ", producer=" + producer.getName() + ", IO=" + ioThreads);
        } finally {
            releaseWriter.countDown();
            if (capture.active()) finish(capture);
        }
    }
}
