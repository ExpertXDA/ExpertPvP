package dev.expertpvp.replay.capture;

import dev.expertpvp.replay.model.EprjModel.*;
import org.junit.jupiter.api.Test;
import java.util.HexFormat;
import static org.junit.jupiter.api.Assertions.*;

final class CaptureBoundsV1Test {
    @Test void literalLittleEndianPayloadAndNegativeHalfOpenBoundaries(){
        VisualAttachment adapter=CaptureBoundsV1.encode(-2,4,-3);byte[] bytes=((OpaqueVisual)adapter.data()).bytes().array();
        assertArrayEquals(HexFormat.of().parseHex("01feffffff04000000fdffffff060406"),bytes);
        var bounds=CaptureBoundsV1.decode(adapter);assertTrue(bounds.contains(new SectionPos(-5,2,-6)));assertTrue(bounds.contains(new SectionPos(0,5,-1)));
        assertFalse(bounds.contains(new SectionPos(-6,2,-6)));assertFalse(bounds.contains(new SectionPos(1,4,-3)));assertFalse(bounds.contains(new SectionPos(-2,6,-3)));assertFalse(bounds.contains(new SectionPos(-2,4,0)));
    }
    @Test void unknownVersionSchemaLengthAndSpansCannotGrantCoverage(){
        VisualAttachment valid=CaptureBoundsV1.encode(0,4,0);byte[] bytes=((OpaqueVisual)valid.data()).bytes().array();
        assertThrows(IllegalArgumentException.class,()->CaptureBoundsV1.decode(new VisualAttachment(CaptureBoundsV1.KEY,2,valid.data())));
        assertThrows(IllegalArgumentException.class,()->CaptureBoundsV1.decode(new VisualAttachment(CaptureBoundsV1.KEY,1,new OpaqueVisual(new Bytes(new byte[15])))));
        bytes[0]=2;assertThrows(IllegalArgumentException.class,()->CaptureBoundsV1.decode(new VisualAttachment(CaptureBoundsV1.KEY,1,new OpaqueVisual(new Bytes(bytes)))));
        bytes[0]=1;bytes[13]=7;assertThrows(IllegalArgumentException.class,()->CaptureBoundsV1.decode(new VisualAttachment(CaptureBoundsV1.KEY,1,new OpaqueVisual(new Bytes(bytes)))));
    }
    @Test void extremeCentersUseCheckedWideGeometryInsteadOfIntegerWrap(){
        var maximum=CaptureBoundsV1.decode(CaptureBoundsV1.encode(Integer.MAX_VALUE,Integer.MAX_VALUE,Integer.MIN_VALUE));
        assertTrue(maximum.contains(new SectionPos(Integer.MAX_VALUE,Integer.MAX_VALUE,Integer.MIN_VALUE)));
        assertTrue(maximum.contains(new SectionPos(Integer.MAX_VALUE-3,Integer.MAX_VALUE-2,Integer.MIN_VALUE)));
        assertFalse(maximum.contains(new SectionPos(Integer.MAX_VALUE-4,Integer.MAX_VALUE,Integer.MIN_VALUE)));
    }
}
