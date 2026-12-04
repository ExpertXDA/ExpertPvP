package dev.expertpvp.replay.playback;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReplayMathTest {
    @Test void quantizationIsSignedAndBounded(){
        for(double value:new double[]{-100000.12345,-16.0001,-.00013,0,.00013,17.25,100000.98765}){
            int q=ReplayMath.quantizePosition(value,-17);
            assertTrue(Math.abs(ReplayMath.position(q,-17)-value)<=1.0/8192);
        }
        assertEquals(Integer.MIN_VALUE,ReplayMath.quantizePosition(Integer.MIN_VALUE/4096.0,0));
        assertEquals(Integer.MAX_VALUE,ReplayMath.quantizePosition(Integer.MAX_VALUE/4096.0,0));
        for(double value:new double[]{Double.NaN,Double.POSITIVE_INFINITY,1e30,524288,-524289})
            assertThrows(IllegalArgumentException.class,()->ReplayMath.quantizePosition(value,0));
    }
    @Test void anglesWrapAndPitchDoesNotUseForbiddenEncoding(){
        assertEquals(0,ReplayMath.yawUnits(360));assertEquals(65535,ReplayMath.yawUnits(-360.0/65536));
        assertEquals(0,ReplayMath.interpolateYaw(359,1,.5),1e-12);
        assertEquals(0,ReplayMath.interpolateYaw(1,359,.5),1e-12);
        assertEquals(90,ReplayMath.interpolateYaw(0,180,.5),1e-12);
        assertEquals(-32767,ReplayMath.pitchUnits(-90));assertEquals(90,ReplayMath.pitchDegrees(32767),1e-12);
        assertThrows(IllegalArgumentException.class,()->ReplayMath.pitchDegrees(-32768));
        assertThrows(IllegalArgumentException.class,()->ReplayMath.pitchUnits(91));
        assertThrows(IllegalArgumentException.class,()->ReplayMath.yawDegrees(65536));
        assertThrows(IllegalArgumentException.class,()->ReplayMath.interpolateYaw(0,1,Double.NaN));
    }
    @Test void lerpAvoidsFiniteSubtractionOverflow(){assertEquals(0,ReplayMath.interpolate(-Double.MAX_VALUE,Double.MAX_VALUE,.5));}
}
