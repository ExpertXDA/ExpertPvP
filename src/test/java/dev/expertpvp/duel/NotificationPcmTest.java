package dev.expertpvp.duel;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NotificationPcmTest {
    private static int sample(byte[] bytes,int at){return (short)((bytes[at]&255)|(bytes[at+1]<<8));}
    @Test void monoBecomesStereoAndUsesOnlyItsOwnGain(){
        var out=NotificationPcm.convert(new short[]{12000,-8000},1,48000,1,.5f);
        assertEquals(8,out.length);assertEquals(6000,sample(out,0));assertEquals(6000,sample(out,2));
        assertEquals(-4000,sample(out,4));assertEquals(-4000,sample(out,6));
    }
    @Test void zeroGainProducesDigitalSilence(){
        assertArrayEquals(new byte[8],NotificationPcm.convert(new short[]{32767,-32768},1,48000,1,0));
    }
    @Test void pitchChangesFrameCountWithoutCrossingStereoChannels(){
        var out=NotificationPcm.convert(new short[]{1000,-1000,2000,-2000,3000,-3000},2,48000,1.5f,1);
        assertEquals(8,out.length);assertEquals(1000,sample(out,0));assertEquals(-1000,sample(out,2));
        assertEquals(2500,sample(out,4));assertEquals(-2500,sample(out,6));
    }
    @Test void invalidAndUnboundedInputCannotAllocateUnboundedPlayback(){
        assertThrows(IllegalArgumentException.class,()->NotificationPcm.convert(new short[1],2,48000,1,1));
        assertThrows(IllegalArgumentException.class,()->NotificationPcm.convert(new short[1],1,48000,Float.NaN,1));
        assertThrows(IllegalArgumentException.class,()->NotificationPcm.convert(new short[480001],1,48000,1,1));
    }
}
