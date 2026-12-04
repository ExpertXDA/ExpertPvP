package dev.expertpvp.replay.independent;

import dev.expertpvp.replay.model.EprjModel;
import dev.expertpvp.replay.storage.EprjException;
import dev.expertpvp.replay.storage.EprjWire;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.zip.CRC32C;
import java.util.zip.Deflater;

import static org.junit.jupiter.api.Assertions.*;

/** Independent literal bytes and JDK CRC/Deflate, never Java writer -> reader as the only oracle. */
final class IndependentFramingTest {
    private static final HexFormat HEX = HexFormat.of();
    private static final String HEADER = "4550524a010000004000000001000000"
            + "00112233445566778899aabbccddeeff"
            + "0807060504030201e803000006030000"
            + "00000000000000000000000000000000";
    private static final String EMPTY_MARKER_FRAME = "01000000010000001f000000000000000000000040420f000000000090d7a00300";

    @Test void format01_literalHeaderHasExactOffsetsAndCanonicalUuid() throws Exception {
        byte[] literal = HEX.parseHex(HEADER);
        assertEquals(64, literal.length);
        var expected = new EprjModel.Header(UUID.fromString("00112233-4455-6677-8899-aabbccddeeff"),
                0x0102030405060708L, 774, 1);
        assertEquals(expected, EprjWire.decodeHeader(literal));
        assertArrayEquals(literal, EprjWire.encodeHeader(expected));
        assertEquals(1000, ByteBuffer.wrap(literal).order(ByteOrder.LITTLE_ENDIAN).getInt(40));
        assertEquals(774, ByteBuffer.wrap(literal).order(ByteOrder.LITTLE_ENDIAN).getInt(44));
    }

    @Test void format01_07_17_headerMutationsAndEveryTruncatedOffsetRejectCleanly() {
        byte[] literal = HEX.parseHex(HEADER);
        for (int length = 0; length < 64; length++) {
            byte[] truncated = Arrays.copyOf(literal, length);
            assertThrows(EprjException.class, () -> EprjWire.decodeHeader(truncated), "header offset " + length);
        }
        for (int offset : new int[]{0, 4, 6, 8, 12, 40, 48, 63}) {
            byte[] changed = literal.clone();
            changed[offset] ^= 0x40;
            assertThrows(EprjException.class, () -> EprjWire.decodeHeader(changed), "header field at " + offset);
        }
    }

    @Test void format02_literalFrameAndCrcAreIndependentOfProductionWriter() throws Exception {
        byte[] literal = HEX.parseHex(EMPTY_MARKER_FRAME);
        CRC32C standardVector = new CRC32C();
        standardVector.update("123456789".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        assertEquals(0xE3069283L, standardVector.getValue());
        CRC32C crc = new CRC32C();
        crc.update(literal, 0, 28);
        crc.update(literal, 32, 1);
        assertEquals(0x03A0D790L, crc.getValue());
        var expected = new EprjModel.Frame(0, 1_000_000, EprjModel.FrameType.USER_MARKERS, false,
                new EprjModel.EventBatch(EprjModel.FrameType.USER_MARKERS, List.of()));
        assertEquals(expected, EprjWire.decodeFrame(literal));
        assertArrayEquals(literal, EprjWire.encodeFrame(expected, false));
    }

    @Test @Timeout(3) void format03_15_declaredOversizeRejectsBeforePayloadRead() {
        for (long stored : new long[]{0, 1_048_577, 0xFFFFFFFFL}) {
            for (long decoded : new long[]{1_048_577, 0xFFFFFFFFL}) {
                byte[] header = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt((int) stored).putInt((int) decoded).putShort((short) 31).put((byte) 0).put((byte) 0)
                        .putLong(0).putLong(0).putInt(0).array();
                assertThrows(EprjException.class, () -> EprjWire.decodeFrame(header));
            }
        }
    }

    @Test @Timeout(5) void format04_literalCountVarintsRejectOverlongOverflowAndTruncation() {
        // BLOCK_DICTIONARY starts with a u32 count. None of these values are canonical valid counts.
        for (String bad : List.of("80", "8080", "808080", "80808080", "8080808080", "ffffffff10", "8000", "8100")) {
            byte[] frame = authoredFrame(2, true, 0, 0, HEX.parseHex(bad), false, -1);
            assertThrows(EprjException.class, () -> EprjWire.decodeFrame(frame), "varuint " + bad);
        }
    }

    @Test @Timeout(5) void format05_invalidUtf8NeverUsesReplacementCharacters() {
        for (String bad : List.of("80", "c0af", "eda080", "f4908080", "e282", "ff")) {
            byte[] invalid = HEX.parseHex(bad);
            byte[] payload = new byte[3 + invalid.length];
            payload[0] = 1; // count
            payload[1] = 1; // air dictionary id
            payload[2] = (byte) invalid.length;
            System.arraycopy(invalid, 0, payload, 3, invalid.length);
            byte[] frame = authoredFrame(2, true, 0, 0, payload, false, -1);
            assertThrows(EprjException.class, () -> EprjWire.decodeFrame(frame), "UTF8 " + bad);
        }
    }

    @Test @Timeout(5) void format15_crcCorrectBombTruncatedAndTrailingDeflateRejectBoundedly() {
        byte[] tenMiB = new byte[10 * 1024 * 1024];
        Arrays.fill(tenMiB, (byte) 'x');
        byte[] bomb = authoredFrame(31, false, 0, 0, tenMiB, true, 1);
        assertThrows(EprjException.class, () -> EprjWire.decodeFrame(bomb));
        byte[] compressed = compress(new byte[]{0});
        for (byte[] damaged : List.of(Arrays.copyOf(compressed, compressed.length - 1),
                concat(compressed, new byte[]{1, 2, 3}), new byte[]{1, 2, 3, 4})) {
            byte[] frame = authoredStoredFrame(31, false, 0, 0, damaged, 1, 1);
            assertThrows(EprjException.class, () -> EprjWire.decodeFrame(frame));
        }
    }

    @Test @Timeout(5) void format02_15_eachTruncatedFrameOffsetAndSeededBitFlipReject() {
        byte[] literal = HEX.parseHex(EMPTY_MARKER_FRAME);
        for (int cut = 0; cut < literal.length; cut++) {
            byte[] truncated = Arrays.copyOf(literal, cut);
            assertThrows(EprjException.class, () -> EprjWire.decodeFrame(truncated), "frame offset " + cut);
        }
        Random random = new Random(0xE0310001L);
        for (int attempt = 0; attempt < 512; attempt++) {
            byte[] corrupted = literal.clone();
            corrupted[random.nextInt(corrupted.length)] ^= (byte) (1 << random.nextInt(8));
            assertThrows(EprjException.class, () -> EprjWire.decodeFrame(corrupted));
        }
    }

    @Test void format07_unknownRequiredRejectsAndUnknownOptionalSkipsWithoutInflation() throws Exception {
        byte[] invalidZlib = {1, 2, 3, 4};
        byte[] optional = authoredStoredFrame(0xFDEA, false, 1, 0, invalidZlib, 1024, 1);
        EprjModel.Frame skipped = EprjWire.decodeFrame(optional);
        assertNull(skipped.type());
        assertFalse(skipped.required());
        var raw = assertInstanceOf(EprjModel.UnknownPayload.class, skipped.payload());
        assertEquals(0xFDEA, raw.rawTypeId());
        assertEquals(1, raw.codec());
        assertEquals(1024, raw.declaredDecodedBytes());
        assertArrayEquals(invalidZlib, raw.storedBytes().array());
        byte[] required = authoredStoredFrame(0xFDEA, true, 1, 0, invalidZlib, 1024, 1);
        assertThrows(EprjException.class, () -> EprjWire.decodeFrame(required));
    }

    /** Independently authored binary envelope, using JDK CRC32C instead of any production encoder. */
    static byte[] authoredFrame(int type, boolean required, long sequence, long baseUs, byte[] payload,
                                boolean compressed, int declaredDecoded) {
        return authoredStoredFrame(type, required, sequence, baseUs, compressed ? compress(payload) : payload,
                declaredDecoded < 0 ? payload.length : declaredDecoded, compressed ? 1 : 0);
    }

    static byte[] authoredStoredFrame(int type, boolean required, long sequence, long baseUs,
                                      byte[] stored, int decodedLength, int codec) {
        ByteBuffer header = ByteBuffer.allocate(32 + stored.length).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(stored.length).putInt(decodedLength).putShort((short) type).put((byte) codec).put((byte) (required ? 1 : 0))
                .putLong(sequence).putLong(baseUs);
        CRC32C crc = new CRC32C();
        crc.update(header.array(), 0, 28);
        crc.update(stored, 0, stored.length);
        header.putInt((int) crc.getValue()).put(stored);
        return header.array();
    }

    private static byte[] compress(byte[] data) {
        Deflater deflater = new Deflater(6);
        try {
            deflater.setInput(data);
            deflater.finish();
            byte[] temporary = new byte[Math.max(1024, data.length + 1024)];
            int length = deflater.deflate(temporary);
            assertTrue(deflater.finished(), "Independent fixture compressor capacity");
            return Arrays.copyOf(temporary, length);
        } finally { deflater.end(); }
    }

    static byte[] concat(byte[] first, byte[] second) {
        byte[] joined = Arrays.copyOf(first, first.length + second.length);
        System.arraycopy(second, 0, joined, first.length, second.length);
        return joined;
    }
}
