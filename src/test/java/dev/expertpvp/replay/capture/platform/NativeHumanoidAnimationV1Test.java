package dev.expertpvp.replay.capture.platform;

import dev.expertpvp.replay.model.EprjModel.*;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NativeHumanoidAnimationV1Test {
    @Test void literalLittleEndianBodyPreservesNativeRawPhase(){
        byte[] literal=HexFormat.of().parseHex("0101000000000000000200000000000000000020410000003f");
        var attachment=new VisualAttachment(NativeHumanoidAnimationV1.KEY,1,new OpaqueVisual(new Bytes(literal)));
        assertEquals(new NativeHumanoidAnimationV1.Sample(1,2,10,.5f),NativeHumanoidAnimationV1.decode(attachment));
        assertEquals(attachment,NativeHumanoidAnimationV1.encode(1,2,10,.5f));
    }
    @Test void hostileVersionLengthAndNonfiniteNeverBecomeNativeAnimation(){
        var valid=NativeHumanoidAnimationV1.encode(0,0,-10_000_000,16);
        assertEquals(-10_000_000,NativeHumanoidAnimationV1.decode(valid).rawWalkPosition());
        assertThrows(IllegalArgumentException.class,()->NativeHumanoidAnimationV1.encode(0,0,Float.NaN,0));
        assertThrows(IllegalArgumentException.class,()->NativeHumanoidAnimationV1.encode(0,0,0,Float.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class,()->NativeHumanoidAnimationV1.encode(0,0,10_000_001,0));
        assertThrows(IllegalArgumentException.class,()->NativeHumanoidAnimationV1.encode(-1,0,0,0));
        assertThrows(IllegalArgumentException.class,()->NativeHumanoidAnimationV1.decode(new VisualAttachment(NativeHumanoidAnimationV1.KEY,2,valid.data())));
        assertThrows(IllegalArgumentException.class,()->NativeHumanoidAnimationV1.decode(new VisualAttachment(NativeHumanoidAnimationV1.KEY,1,new OpaqueVisual(new Bytes(new byte[26])))));
    }
}
