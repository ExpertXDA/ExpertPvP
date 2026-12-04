package dev.expertpvp.replay.independent;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.EprjException;
import dev.expertpvp.replay.storage.EprjWire;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class IndependentPayloadOracleTest {
    @Test void format02_literalTemporalPrefixIncludesSeparateTickSequenceAndNegativeOrigin() throws Exception {
        byte[] bytes = IndependentGoldenVectors.bytes(IndependentGoldenVectors.NEGATIVE_EPOCH);
        var expected = new EventBatch(FrameType.EPOCH_BEGIN, List.of(new TimedEvent(new Stamp(1000, 1, 7),
                new EpochBegin(1, "minecraft:overworld", -32, -16, 48, Reason.MATCH_START, 3L))));
        assertEquals(expected, EprjWire.decodePayload(FrameType.EPOCH_BEGIN, bytes, 1000));
        assertArrayEquals(bytes, EprjWire.encodePayload(FrameType.EPOCH_BEGIN, expected, 1000));
    }

    @Test void format08_independentSparsePageDigestPackingAndKnownMaskArePreserved() throws Exception {
        byte[] literal = IndependentGoldenVectors.bytes(IndependentGoldenVectors.SPARSE_PAGE);
        SectionPages decoded = (SectionPages) EprjWire.decodePayload(FrameType.SECTION_PAGE, literal, 0);
        assertEquals(1, decoded.pages().size());
        SectionPage page = decoded.pages().getFirst();
        assertEquals(7, page.pageId());
        assertEquals(List.of(0, 1, 2, 3, 4), page.palette());
        assertEquals(3, page.bits());
        assertEquals(KnownMaskMode.BITSET, page.knownMode());
        byte[] packed = page.packed().array(), known = page.knownMask().array();
        assertEquals(3, manualState(page.palette(), packed, 3, 0));
        assertEquals(1, manualState(page.palette(), packed, 3, 63));
        assertEquals(0, manualState(page.palette(), packed, 3, 64));
        assertEquals(4, manualState(page.palette(), packed, 3, 4095));
        assertTrue((known[63 / 8] & (1 << (63 % 8))) != 0);
        assertFalse((known[64 / 8] & (1 << (64 % 8))) != 0);
        assertArrayEquals(literal, EprjWire.encodePayload(FrameType.SECTION_PAGE, decoded, 0));
    }

    @Test void format11_sameTickTwoEditsHaveDifferentEventSequencesAndDoNotCollapse() throws Exception {
        byte[] literal = IndependentGoldenVectors.bytes(IndependentGoldenVectors.SAME_TICK_EDITS);
        SectionPos position = new SectionPos(-2, -1, 3);
        var expected = new EventBatch(FrameType.BLOCK_EVENTS, List.of(
                new TimedEvent(new Stamp(2000, 3, 7), new BlockChange(1, position, 1, 0, 2, 4, Provenance.CLIENT_OBSERVED, null)),
                new TimedEvent(new Stamp(2000, 4, 7), new BlockChange(1, position, 1, 0, 4, 2, Provenance.CLIENT_OBSERVED, null))));
        assertEquals(expected, EprjWire.decodePayload(FrameType.BLOCK_EVENTS, literal, 2000));
        assertArrayEquals(literal, EprjWire.encodePayload(FrameType.BLOCK_EVENTS, expected, 2000));
    }

    @Test @Timeout(5) void format06_entityTeleportFinitePositionAndPitchBoundsAreStrict() throws Exception {
        assertDoesNotThrow(() -> EprjWire.decodePayload(FrameType.ENTITY_EVENTS, teleport(1), 0));
        for (double value : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
                Double.longBitsToDouble(0x7ff0000000000001L)}) {
            assertThrows(EprjException.class, () -> EprjWire.decodePayload(FrameType.ENTITY_EVENTS, teleport(value), 0));
        }
        byte[] invalidPitch = teleport(1);
        invalidPitch[33] = 0;
        invalidPitch[34] = (byte) 128;
        assertThrows(EprjException.class, () -> EprjWire.decodePayload(FrameType.ENTITY_EVENTS, invalidPitch, 0));
    }

    @Test void format04_07_unknownFieldMasksPosesAndSemanticUnsignedOverflowReject() {
        for (String bad : List.of(
                "010001070201018010", // SAMPLE mask bit11 is unassigned
                "010001070201011012", // SAMPLE pose18 is unassigned
                "0180808080808080808001", // time delta2^63 is not a semantic Java long
                "01000107070101" // entity opcode7 is unassigned
        )) {
            byte[] bytes = HexFormat.of().parseHex(bad);
            assertThrows(EprjException.class, () -> EprjWire.decodePayload(FrameType.ENTITY_EVENTS, bytes, 0));
        }
    }

    @Test @Timeout(5) void format09_exactPalette4096AcceptedAnd4097RejectedWithCompleteBodies() throws Exception {
        SectionPages maximum = (SectionPages) EprjWire.decodePayload(FrameType.SECTION_PAGE, authoredDensePage(4096), 0);
        assertEquals(4096, maximum.pages().getFirst().palette().size());
        assertThrows(EprjException.class, () -> EprjWire.decodePayload(FrameType.SECTION_PAGE, authoredDensePage(4097), 0));
    }

    @Test void literalGoldenFilesAreFrozenByIndependentSha256Values() throws Exception {
        for (String[] pair : List.of(
                new String[]{IndependentGoldenVectors.HEADER, IndependentGoldenVectors.HEADER_SHA256},
                new String[]{IndependentGoldenVectors.EMPTY_MARKER_FRAME, IndependentGoldenVectors.EMPTY_MARKER_FRAME_SHA256},
                new String[]{IndependentGoldenVectors.NEGATIVE_EPOCH, IndependentGoldenVectors.NEGATIVE_EPOCH_SHA256},
                new String[]{IndependentGoldenVectors.SPARSE_PAGE, IndependentGoldenVectors.SPARSE_PAGE_SHA256},
                new String[]{IndependentGoldenVectors.SAME_TICK_EDITS, IndependentGoldenVectors.SAME_TICK_EDITS_SHA256},
                new String[]{IndependentGoldenVectors.MINIMAL_JOURNAL, IndependentGoldenVectors.MINIMAL_JOURNAL_SHA256})) {
            assertEquals(pair[1], HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(IndependentGoldenVectors.bytes(pair[0]))));
        }
    }

    @Test void format05_metaNonAsciiUnicodeEscapeDigitsAndNumericTokensRejectWithValidFrameCrc() throws Exception {
        String base = "{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],"
                + "\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,"
                + "\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}";
        assertDoesNotThrow(() -> EprjWire.decodeFrame(metaFrame(base)));
        String backslash = Character.toString((char) 92);
        for (String malformed : List.of(
                base.replace("0.3.0-alpha.1", "0.3.0-alpha." + backslash + "u００３１"),
                base.replace("\"dictionaryVersion\":1", "\"dictionaryVersion\":１"),
                base.replace("0.3.0-alpha.1", "0.3.0-alpha." + backslash + "uD800"))) {
            byte[] honestCrcFrame = metaFrame(malformed);
            assertThrows(EprjException.class, () -> EprjWire.decodeFrame(honestCrcFrame));
        }
    }

    private static int manualState(List<Integer> palette, byte[] packed, int bits, int cell) {
        int local = 0;
        for (int bit = 0; bit < bits; bit++) {
            int offset = cell * bits + bit;
            if ((packed[offset / 8] & (1 << (offset % 8))) != 0) local |= 1 << bit;
        }
        return palette.get(local);
    }

    private static byte[] teleport(double x) {
        return ByteBuffer.allocate(39).order(ByteOrder.LITTLE_ENDIAN)
                .put(new byte[]{1, 0, 1, 7, 5, 1, 1})
                .putDouble(x).putDouble(2).putDouble(3).putShort((short) 65535).putShort((short) 0)
                .putShort((short) 123).putShort((short) 345).array();
    }

    private static byte[] metaFrame(String json) throws Exception {
        byte[] utf8 = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        variable(payload, utf8.length);
        payload.write(utf8);
        return IndependentFramingTest.authoredFrame(1, true, 0, 0, payload.toByteArray(), false, -1);
    }

    private static byte[] authoredDensePage(int paletteCount) throws Exception {
        int bits = 32 - Integer.numberOfLeadingZeros(paletteCount - 1);
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        variable(content, paletteCount);
        for (int state = 1; state <= paletteCount; state++) variable(content, state);
        content.write(bits);
        byte[] packed = new byte[(4096 * bits + 7) / 8];
        for (int cell = 0; cell < 4096; cell++) for (int bit = 0; bit < bits; bit++) if ((cell & (1 << bit)) != 0) {
            int offset = cell * bits + bit;
            packed[offset / 8] |= (byte) (1 << (offset % 8));
        }
        variable(content, packed.length);
        content.write(packed);
        content.write(0); // FULL known mask
        content.write(0); // no light/biome/visual presence
        byte[] canonical = content.toByteArray();
        ByteArrayOutputStream page = new ByteArrayOutputStream();
        variable(page, 1); // page count
        variable(page, 1); // page id, outside content digest
        page.write(canonical);
        page.write(MessageDigest.getInstance("SHA-256").digest(canonical));
        return page.toByteArray();
    }

    private static void variable(ByteArrayOutputStream out, int value) {
        do {
            int part = value & 127;
            value >>>= 7;
            out.write(part | (value == 0 ? 0 : 128));
        } while (value != 0);
    }
}
