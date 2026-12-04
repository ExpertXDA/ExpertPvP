package dev.expertpvp.input;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ClickCounterTest {
    @Test void slidingWindowCountsPressesIndependentlyAndExpires() {
        var counter=new ClickCounter();
        counter.press(0,0);counter.press(0,500_000_000L);counter.press(1,900_000_000L);
        assertEquals(2,counter.cps(0,999_000_000L,1));assertEquals(1,counter.cps(1,999_000_000L,1));
        assertEquals(1,counter.cps(0,1_000_000_000L,1));assertEquals(0,counter.cps(0,1_500_000_000L,1));
        assertEquals(0,counter.cps(1,2_000_000_000L,1));
    }
    @Test void configurableWindowIsAveragesPerSecondAndClearWorks() {
        var counter=new ClickCounter();counter.press(0,0);counter.press(0,100_000_000L);
        assertEquals(4,counter.cps(0,200_000_000L,.5));
        counter.clear();assertEquals(0,counter.cps(0,200_000_000L,.5));
    }
    @Test void storageBoundedUnderBurstAndRecovers() {
        var counter=new ClickCounter();for(int i=0;i<100_000;i++)counter.press(0,i);
        assertTrue(counter.cps(0,100_000,1)<=2048);
        assertEquals(0,counter.cps(0,2_000_000_000L,1));
        counter.press(0,2_000_000_001L);assertEquals(1,counter.cps(0,2_000_000_002L,1));
    }
}
