package dev.expertpvp.replay.independent.p4;

import dev.expertpvp.replay.capture.platform.NativeHumanoidAnimationV1;
import dev.expertpvp.replay.model.EprjModel.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Literal approved optional25-byte adapter vectors; frozen normalized WALK is not reinterpreted. */
final class IndependentP4NativeAnimationTest {
    private static final byte[] GOLDEN=HexFormat.of().parseHex("0108070605040302011817161514131211000048c10000403f");
    private static VisualAttachment attachment(byte[] bytes){return new VisualAttachment("expertpvp:native_humanoid_animation",1,new OpaqueVisual(new Bytes(bytes)));}

    @Test void literalLittleEndianSampleHasIndependentExactBytesAndValues() {
        var sample=NativeHumanoidAnimationV1.decode(attachment(GOLDEN));
        assertEquals(0x0102030405060708L,sample.timeUs());
        assertEquals(0x1112131415161718L,sample.clientTickSeq());
        assertEquals(-12.5f,sample.rawWalkPosition());assertEquals(.75f,sample.walkSpeed());
        var encoded=(OpaqueVisual)NativeHumanoidAnimationV1.encode(0x0102030405060708L,0x1112131415161718L,-12.5f,.75f).data();
        assertArrayEquals(GOLDEN,encoded.bytes().array());
    }

    @Test void everyTruncationAndReservedSchemaRejectWithoutAllocationFromDeclaredInput() {
        for(int size=0;size<25;size++){byte[] shortened=Arrays.copyOf(GOLDEN,size);assertThrows(IllegalArgumentException.class,()->NativeHumanoidAnimationV1.decode(attachment(shortened)));}
        byte[] longer=Arrays.copyOf(GOLDEN,26);assertThrows(IllegalArgumentException.class,()->NativeHumanoidAnimationV1.decode(attachment(longer)));
        byte[] reserved=GOLDEN.clone();reserved[0]=2;assertThrows(IllegalArgumentException.class,()->NativeHumanoidAnimationV1.decode(attachment(reserved)));
        assertThrows(IllegalArgumentException.class,()->NativeHumanoidAnimationV1.decode(new VisualAttachment("expertpvp:native_humanoid_animation",2,new OpaqueVisual(new Bytes(GOLDEN)))));
    }

    @Test void negativeClockNonFiniteOrUnboundedNativeChannelsAreNotAccepted() {
        byte[] negative=GOLDEN.clone();negative[8]=(byte)0x80;assertThrows(IllegalArgumentException.class,()->NativeHumanoidAnimationV1.decode(attachment(negative)));
        byte[] nan=GOLDEN.clone();nan[17]=0;nan[18]=0;nan[19]=(byte)0xC0;nan[20]=0x7F;
        assertThrows(IllegalArgumentException.class,()->NativeHumanoidAnimationV1.decode(attachment(nan)));
        assertThrows(IllegalArgumentException.class,()->NativeHumanoidAnimationV1.encode(0,0,10_000_001,1));
        assertThrows(IllegalArgumentException.class,()->NativeHumanoidAnimationV1.encode(0,0,1,16.01f));
        assertThrows(IllegalArgumentException.class,()->NativeHumanoidAnimationV1.encode(0,0,1,-.01f));
    }
}
