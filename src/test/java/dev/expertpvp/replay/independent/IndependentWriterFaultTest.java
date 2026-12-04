package dev.expertpvp.replay.independent;

import com.google.gson.GsonBuilder;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.EprjJournalReader;
import dev.expertpvp.replay.storage.EprjJournalWriter;
import dev.expertpvp.replay.storage.EprjLimits;
import dev.expertpvp.replay.storage.EprjWire;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

final class IndependentWriterFaultTest {
    @TempDir Path temporary;
    private static final Path EVIDENCE = Path.of(System.getProperty("expertpvp.independentOut", "build/test-evidence/p1-independent"));

    @Test void format14_successfulCommitPublishesCatalogAndRemainsReadable() throws Exception {
        Path target = temporary.resolve("independent-writer.eprj");
        try (var writer = new EprjJournalWriter(target, header(), EprjLimits.DEFAULT)) {
            for (Frame frame : authoredFrames()) writer.append(frame);
            var result = writer.commit(Reason.MANUAL);
            assertEquals("READY", result.status().toString());
            assertEquals("READY", writer.status().toString());
            assertEquals(target, result.journal());
            assertTrue(Files.isRegularFile(result.manifest()));
            assertFalse(Files.exists(writer.partPath()));
            try (var reader = new EprjJournalReader(target, EprjLimits.DEFAULT)) {
                assertEquals("READY", reader.status().toString());
                assertEquals(5, reader.frameCount());
                var epoch = (EventBatch) reader.readFrame(1).payload();
                assertEquals(new Stamp(1000, 1, 7), epoch.events().getFirst().stamp());
                assertEquals(new EpochBegin(1, "minecraft:overworld", -32, -16, 48, Reason.MATCH_START, 3L), epoch.events().getFirst().event());
            }
            Files.createDirectories(EVIDENCE);
            Files.copy(target, EVIDENCE.resolve("writer-generated.eprj"), StandardCopyOption.REPLACE_EXISTING);
            Files.copy(result.manifest(), EVIDENCE.resolve("writer-generated.json"), StandardCopyOption.REPLACE_EXISTING);
            if (Files.exists(result.index())) Files.copy(result.index(), EVIDENCE.resolve("writer-generated.idx"), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    @Test @Timeout(10) void format14_openFailureDoesNotCreateAnyPublishedArtifact() throws Exception {
        Path target = temporary.resolve("open-failure.eprj");
        assertThrows(IOException.class, () -> new EprjJournalWriter(target, header(), EprjLimits.DEFAULT, (operation, path) -> {
            if (operation == EprjJournalWriter.Operation.OPEN) throw new IOException("Independent injected OPEN failure");
        }));
        assertFalse(Files.exists(target));
        assertFalse(Files.exists(target.resolveSibling("open-failure.json")));
    }

    @Test @Timeout(20) void format14_eachWriteForceCloseRenameManifestFailureIsIoFailedWithoutCatalogReady() throws Exception {
        Map<String, Object> observations = new LinkedHashMap<>();
        for (var operation : List.of(EprjJournalWriter.Operation.WRITE, EprjJournalWriter.Operation.FORCE,
                EprjJournalWriter.Operation.CLOSE, EprjJournalWriter.Operation.RENAME, EprjJournalWriter.Operation.MANIFEST)) {
            Path target = temporary.resolve(operation.name().toLowerCase(java.util.Locale.ROOT) + ".eprj");
            AtomicBoolean armed = new AtomicBoolean();
            EprjJournalWriter writer = new EprjJournalWriter(target, header(), EprjLimits.DEFAULT, (at, path) -> {
                if (at == operation && armed.compareAndSet(true, false)) throw new IOException("Independent injected " + operation + " failure");
            });
            try {
                List<Frame> frames = authoredFrames();
                writer.append(frames.getFirst());
                if (operation == EprjJournalWriter.Operation.WRITE) {
                    armed.set(true);
                    assertThrows(IOException.class, () -> writer.append(frames.get(1)), operation.name());
                } else {
                    for (int frame = 1; frame < frames.size(); frame++) writer.append(frames.get(frame));
                    armed.set(true);
                    assertThrows(IOException.class, () -> writer.commit(Reason.MANUAL), operation.name());
                }
                assertEquals("IO_FAILED", writer.status().toString(), operation.name());
                assertFalse(Files.exists(writer.manifestPath()), "No catalog READY may be published after " + operation);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("writerStatus", writer.status().toString());
                row.put("journalExists", Files.exists(writer.targetPath()));
                row.put("partExists", Files.exists(writer.partPath()));
                row.put("catalogExists", Files.exists(writer.manifestPath()));
                row.put("scope", "MANIFEST failure may leave a complete orphan journal; it is not a published catalog entry");
                observations.put(operation.name(), row);
            } finally {
                try { writer.close(); } catch (IOException expectedFailedClose) { }
            }
        }
        Files.createDirectories(EVIDENCE);
        Files.writeString(EVIDENCE.resolve("writer-faults.json"), new GsonBuilder().setPrettyPrinting().create().toJson(observations));
        System.out.println("FORMAT-14 injected I/O failure observations: " + observations);
    }

    @Test void format14_existingCommittedJournalCannotBeOverwrittenByAnotherWriter() throws Exception {
        Path target = temporary.resolve("already-saved.eprj");
        byte[] original = IndependentGoldenVectors.bytes(IndependentGoldenVectors.MINIMAL_JOURNAL);
        Files.write(target, original);
        assertThrows(IOException.class, () -> { try (var ignored = new EprjJournalWriter(target, header(), EprjLimits.DEFAULT)) { } });
        assertArrayEquals(original, Files.readAllBytes(target));
    }

    private static Header header() throws Exception {
        return EprjWire.decodeHeader(IndependentGoldenVectors.bytes(IndependentGoldenVectors.HEADER));
    }

    /** Decode independent literal input frames, never obtain test inputs from the writer being tested. */
    private static List<Frame> authoredFrames() throws Exception {
        byte[] bytes = IndependentGoldenVectors.bytes(IndependentGoldenVectors.MINIMAL_JOURNAL);
        ByteBuffer header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        List<Frame> frames = new ArrayList<>();
        int offset = 64;
        for (int frame = 0; frame < 3; frame++) {
            int next = offset + 32 + header.getInt(offset);
            frames.add(EprjWire.decodeFrame(Arrays.copyOfRange(bytes, offset, next)));
            offset = next;
        }
        return frames;
    }
}
