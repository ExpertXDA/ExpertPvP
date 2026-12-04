package dev.expertpvp.replay.independent;

import com.google.gson.GsonBuilder;
import dev.expertpvp.replay.storage.ByteBudget;
import dev.expertpvp.replay.storage.EprjJournalReader;
import dev.expertpvp.replay.storage.EprjLimits;
import dev.expertpvp.replay.storage.EprjRecovery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class IndependentRecoveryTest {
    @TempDir Path temporary;

    @Test @Timeout(15) void format13_validPrefixRecoveryCreatesNewPartialCopyAndPreservesEverySourceByte() throws Exception {
        byte[] complete = IndependentGoldenVectors.bytes(IndependentGoldenVectors.MINIMAL_JOURNAL);
        List<Map<String, Object>> observations = new ArrayList<>();
        for (int cut : new int[]{367, 451, 542, complete.length - 12, complete.length}) {
            Path source = temporary.resolve("source-" + cut + ".part");
            Path managed = Files.createDirectory(temporary.resolve("managed-" + cut));
            byte[] original = Arrays.copyOf(complete, cut);
            Files.write(source, original);
            ByteBudget budget = new ByteBudget(EprjLimits.DEFAULT.managedBytes());
            var recovered = EprjRecovery.recover(source, managed, EprjLimits.DEFAULT, budget);
            assertEquals("RECOVERED_PARTIAL", recovered.status().toString());
            assertArrayEquals(original, Files.readAllBytes(source), "Recovery never rewrites its source .part");
            assertNotEquals(source, recovered.recoveredJournal());
            assertTrue(recovered.recoveredJournal().toAbsolutePath().normalize().startsWith(managed.toAbsolutePath().normalize()));
            assertTrue(Files.isRegularFile(recovered.manifest()));
            assertFalse(Files.readString(recovered.manifest()).contains("\"READY\""), "Recovery must not publish catalog READY");
            assertEquals(0, budget.used(), "Recovery releases shared reservations after returning");
            try (var reader = new EprjJournalReader(recovered.recoveredJournal(), EprjLimits.DEFAULT, budget)) {
                assertNotEquals("READY", reader.status().toString());
                assertTrue(reader.frameCount() <= 4, "Recovered copy has no complete footer");
            }
            assertEquals(0, budget.used(), "Recovered reader releases shared reservations on close");
            assertTrue(budget.peak() <= EprjLimits.DEFAULT.managedBytes());
            Map<String, Object> observation = new LinkedHashMap<>();
            observation.put("cut", cut);
            observation.put("status", recovered.status().toString());
            observation.put("recoveredBytes", recovered.recoveredBytes());
            observation.put("frames", recovered.recoveredFrames());
            observation.put("events", recovered.recoveredEvents());
            observation.put("stopReason", recovered.stopReason());
            observation.put("managedPeakBytes", budget.peak());
            observation.put("managedBytesAfterClose", budget.used());
            observations.add(observation);
        }
        Path out = Path.of(System.getProperty("expertpvp.independentOut", "build/test-evidence/p1-independent"));
        Files.createDirectories(out);
        Files.writeString(out.resolve("recovery-prefixes.json"), new GsonBuilder().setPrettyPrinting().create().toJson(observations));
        System.out.println("FORMAT-13 independent recovery copies: " + observations);
    }
}
