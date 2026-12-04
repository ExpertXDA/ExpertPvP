package dev.expertpvp.replay.independent;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.EprjException;
import dev.expertpvp.replay.storage.EprjJournalReader;
import dev.expertpvp.replay.storage.EprjLimits;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32C;

import static org.junit.jupiter.api.Assertions.*;

final class IndependentJournalAdversarialTest {
    @TempDir Path temporary;

    @Test void format01_02_13_independentlyAuthoredCompleteJournalIsReady() throws Exception {
        Path file = temporary.resolve("independent-golden.eprj");
        byte[] literal = IndependentGoldenVectors.bytes(IndependentGoldenVectors.MINIMAL_JOURNAL);
        Files.write(file, literal);
        try (var reader = new EprjJournalReader(file, EprjLimits.DEFAULT)) {
            assertEquals("READY", reader.status().toString());
            assertEquals(5, reader.frameCount());
            assertEquals(new Header(java.util.UUID.fromString("00112233-4455-6677-8899-aabbccddeeff"), 0x0102030405060708L, 774, 1), reader.header());
            assertEquals(FrameType.EPOCH_BEGIN, reader.readFrame(1).type());
            var events = (EventBatch) reader.readFrame(1).payload();
            assertEquals(new Stamp(1000, 1, 7), events.events().getFirst().stamp());
        }
        assertArrayEquals(literal, Files.readAllBytes(file), "Read-only validation preserves the external input");
    }

    @Test @Timeout(30) void format13_everyTruncatedByteOffsetIsNeverReady() throws Exception {
        byte[] complete = IndependentGoldenVectors.bytes(IndependentGoldenVectors.MINIMAL_JOURNAL);
        Path truncated = temporary.resolve("each-cut.part");
        Map<String, Integer> outcomes = new LinkedHashMap<>();
        for (int cut = 0; cut < complete.length; cut++) {
            Files.write(truncated, Arrays.copyOf(complete, cut));
            try (var reader = new EprjJournalReader(truncated, EprjLimits.DEFAULT)) {
                String status = reader.status().toString();
                assertNotEquals("READY", status, "Cut " + cut + " has no intact footer");
                outcomes.merge(status, 1, Integer::sum);
            } catch (EprjException expectedRejection) {
                outcomes.merge(expectedRejection.code(), 1, Integer::sum);
            }
            assertEquals(cut, Files.size(truncated), "Recovery scan must not rewrite the source prefix");
        }
        assertEquals(complete.length, outcomes.values().stream().mapToInt(Integer::intValue).sum());
        System.out.println("FORMAT-13 each-offset truncation: " + outcomes + "; offsets=" + complete.length);
    }

    @Test void format02_duplicateFrameSequenceWithRepairedCrcAndFooterCannotBecomeReady() throws Exception {
        byte[] data = IndependentGoldenVectors.bytes(IndependentGoldenVectors.MINIMAL_JOURNAL);
        ByteBuffer bytes = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int cursor = 64;
        int footer = -1;
        for (int frame = 0; frame < 5; frame++) {
            int size = bytes.getInt(cursor);
            if (frame == 1) {
                bytes.putLong(cursor + 12, 0); // Duplicate META sequence; all checksums below are repaired.
                updateCrc(data, cursor);
            }
            if (frame == 4) footer = cursor;
            cursor += 32 + size;
        }
        assertTrue(footer > 64);
        byte[] prefixHash = MessageDigest.getInstance("SHA-256").digest(Arrays.copyOf(data, footer));
        // Frozen footer ends with prefixSha256[32].
        System.arraycopy(prefixHash, 0, data, data.length - 32, 32);
        updateCrc(data, footer);
        Path file = temporary.resolve("duplicate-frame-seq.eprj");
        Files.write(file, data);
        assertNotReady(file);
    }

    @Test void format16_maliciousMetadataCannotWriteOrReadAnOutsideTarget() throws Exception {
        Path outside = temporary.resolve("outside-sentinel.txt");
        Files.writeString(outside, "KEEP THIS ORIGINAL SENTINEL", StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(outside);
        String minimal = "{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],"
                + "\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,"
                + "\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}";
        for (String injected : new String[]{
                minimal.substring(0, minimal.length() - 1) + ",\"outputPath\":\"../outside-sentinel.txt\"}",
                minimal.substring(0, minimal.length() - 1) + ",\"host\":\"file:///C:/outside-sentinel.txt\"}",
                minimal.substring(0, minimal.length() - 1) + ",\"javaClass\":\"java.lang.Runtime\"}",
                minimal.replace("\"recordTokens\":false", "\"recordTokens\":true"),
                minimal.replace("\"gameVersion\":\"1.21.11\"", "\"gameVersion\":\"1.21.11\",\"gameVersion\":\"evil\"")}) {
            byte[] text = injected.getBytes(StandardCharsets.UTF_8);
            java.io.ByteArrayOutputStream payload = new java.io.ByteArrayOutputStream();
            variable(payload, text.length);
            payload.write(text);
            byte[] frame = IndependentFramingTest.authoredFrame(1, true, 0, 0, payload.toByteArray(), false, -1);
            Path source = temporary.resolve("malicious-meta.eprj");
            byte[] input = IndependentFramingTest.concat(IndependentGoldenVectors.bytes(IndependentGoldenVectors.HEADER), frame);
            Files.write(source, input);
            assertNotReady(source);
            assertArrayEquals(input, Files.readAllBytes(source));
            assertArrayEquals(before, Files.readAllBytes(outside));
        }
    }

    @Test void format17_futureMajorExternalFileRejectsWithoutModifyingInput() throws Exception {
        byte[] future = IndependentGoldenVectors.bytes(IndependentGoldenVectors.MINIMAL_JOURNAL);
        future[4] = 2;
        Path external = temporary.resolve("external-future-major.eprj");
        Files.write(external, future);
        assertThrows(EprjException.class, () -> { try (var ignored = new EprjJournalReader(external, EprjLimits.DEFAULT)) { } });
        assertArrayEquals(future, Files.readAllBytes(external));
    }

    @Test @Timeout(45) void format18_actualMillionAndOneFramesRejectInside128MiBHeap() throws Exception {
        Path large = temporary.resolve("million-and-one.eprj");
        byte[] minimal = IndependentGoldenVectors.bytes(IndependentGoldenVectors.MINIMAL_JOURNAL);
        ByteBuffer golden = ByteBuffer.wrap(minimal).order(ByteOrder.LITTLE_ENDIAN);
        int firstFrameBytes = 32 + golden.getInt(64);
        byte[] optional = new byte[32];
        ByteBuffer header = ByteBuffer.wrap(optional).order(ByteOrder.LITTLE_ENDIAN);
        header.putShort(8, (short) 0xFDEA); // Unknown optional type, zero RAW payload.
        CRC32C crc = new CRC32C();
        try (var stream = new BufferedOutputStream(Files.newOutputStream(large), 256 * 1024)) {
            stream.write(minimal, 0, 64 + firstFrameBytes);
            for (int frame = 1; frame <= 1_000_000; frame++) {
                header.putLong(12, frame);
                crc.reset(); crc.update(optional, 0, 28);
                header.putInt(28, (int) crc.getValue());
                stream.write(optional);
            }
        }
        assertEquals(32_000_000L + 64 + firstFrameBytes, Files.size(large));
        Path log = temporary.resolve("forked-reader.json");
        String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        Process probe = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                "-Xmx128m", "-XX:+ExitOnOutOfMemoryError", "-cp", probeClasspath(),
                IndependentReaderProbe.class.getName(), large.toString()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!probe.waitFor(30, TimeUnit.SECONDS)) {
            probe.destroyForcibly();
            fail("Million-frame production probe exceeded its 30 second / 128 MiB JVM bound");
        }
        String output = Files.readString(log);
        System.out.println("FORMAT-18 bounded probe: " + output.strip() + "; fileBytes=" + Files.size(large)
                + "; sha256=" + HexFormat.of().formatHex(hashFile(large)));
        assertEquals(2, probe.exitValue(), output);
        assertTrue(output.contains("\"status\":\"REJECTED\""), output);
        assertFalse(output.contains("OutOfMemory"), output);
    }

    private static void assertNotReady(Path file) throws Exception {
        try (var reader = new EprjJournalReader(file, EprjLimits.DEFAULT)) {
            assertNotEquals("READY", reader.status().toString(), "Malformed input must not be published READY");
        } catch (EprjException expectedRejection) {
            // A checked rejection is a valid outcome; VM/runtime failures are not swallowed.
        }
    }

    private static void updateCrc(byte[] data, int frameOffset) {
        ByteBuffer bytes = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        CRC32C crc = new CRC32C();
        crc.update(data, frameOffset, 28);
        crc.update(data, frameOffset + 32, bytes.getInt(frameOffset));
        bytes.putInt(frameOffset + 28, (int) crc.getValue());
    }

    private static byte[] hashFile(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (var stream = Files.newInputStream(path)) {
            byte[] buffer = new byte[65536];
            for (int count; (count = stream.read(buffer)) >= 0;) digest.update(buffer, 0, count);
        }
        return digest.digest();
    }

    private static String probeClasspath() throws Exception {
        // Gradle's java.class.path may contain only its worker bootstrap JAR.
        // These independently located code sources contain all pure-core dependencies.
        var entries = new java.util.LinkedHashSet<String>();
        for (Class<?> type : new Class<?>[]{IndependentReaderProbe.class, EprjJournalReader.class, com.google.gson.Gson.class})
            entries.add(Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        return String.join(java.io.File.pathSeparator, entries);
    }

    private static void variable(java.io.ByteArrayOutputStream out, int value) {
        do { int part = value & 127; value >>>= 7; out.write(part | (value == 0 ? 0 : 128)); } while (value != 0);
    }
}
