package dev.expertpvp.replay.independent.p4;

import dev.expertpvp.replay.player.*;
import dev.expertpvp.replay.model.EprjModel.Stamp;
import dev.expertpvp.replay.storage.ByteBudget;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Independent elapsed-time and sparse recorded-tick fixtures; no frame count is used as playback time. */
final class IndependentP4ClockTest {
    @Test void view02_nonuniformFrameSchedulesHaveLiteralIndependentCursorAtEverySupportedSpeed() {
        double[] speeds={.1,.5,1,2,4}; long[] expected={310_000,1_550_000,3_100_000,6_200_000,12_400_000};
        long[][] schedules={{0,3_100_000_000L},{0,1,2,10_000,200_000_001,1_234_567_890,3_100_000_000L}};
        for(int rate=0;rate<speeds.length;rate++)for(long[] schedule:schedules){
            var clock=new PlaybackClock();clock.range(12_345,20_000_000);clock.speed(speeds[rate]);clock.paused(false);
            for(long tick:schedule)clock.advance(tick);
            assertEquals(12_345+expected[rate],clock.timeUs());
        }
    }

    @Test void view01_02_speedPauseSeekTransitionsDoNotConsumeUnanchoredWallTime() {
        var clock=new PlaybackClock();clock.range(0,100_000_000);clock.paused(false);
        clock.advance(1_000_000_000);clock.advance(1_200_000_000);assertEquals(200_000,clock.timeUs());
        clock.speed(2);clock.advance(9_000_000_000L);clock.advance(9_250_000_000L);assertEquals(700_000,clock.timeUs());
        clock.paused(true);clock.advance(30_000_000_000L);clock.advance(60_000_000_000L);assertEquals(700_000,clock.timeUs());
        clock.seek(1_234_567);clock.paused(false);clock.advance(100_000_000_000L);clock.advance(100_100_000_000L);assertEquals(1_434_567,clock.timeUs());
    }

    @Test void view02_subMicrosecondFractionsSurviveManyTinyFramesAndRejectedClockSample() {
        var clock=new PlaybackClock();clock.range(0,1000);clock.speed(.1);clock.paused(false);clock.advance(0);
        for(int n=1;n<=9999;n++)clock.advance(n);
        assertEquals(0,clock.timeUs());clock.advance(10_000);assertEquals(1,clock.timeUs());
        assertThrows(IllegalArgumentException.class,()->clock.advance(9_999));
        clock.advance(20_000);assertEquals(2,clock.timeUs());
        assertThrows(IllegalArgumentException.class,()->clock.speed(Double.POSITIVE_INFINITY));
        assertEquals(.1,clock.speed());
    }

    @Test void view03_oneStepUsesSparseObservedTickEndsAndExactSameTimeSequence() throws Exception {
        var budget=new ByteBudget(1024*1024);
        try(var ticks=new ObservedTickIndex(budget)){
            ticks.accept(new Stamp(5,100,1000));ticks.accept(new Stamp(8,101,1000));
            ticks.accept(new Stamp(8,102,1001));ticks.accept(new Stamp(9_000_000,900,9000));
            assertEquals(3,ticks.size());
            assertEquals(new Stamp(8,101,1000),ticks.next(new Stamp(5,100,1000)).orElseThrow());
            assertEquals(new Stamp(8,102,1001),ticks.next(new Stamp(8,101,1000)).orElseThrow());
            assertEquals(new Stamp(9_000_000,900,9000),ticks.next(new Stamp(8,102,1001)).orElseThrow());
            assertEquals(new Stamp(8,102,1001),ticks.previous(new Stamp(9_000_000,900,9000)).orElseThrow());
            assertTrue(ticks.next(new Stamp(9_000_000,900,9000)).isEmpty());
            assertThrows(IllegalArgumentException.class,()->ticks.accept(new Stamp(9_000_001,901,8999)));
            assertEquals(3,ticks.size());
        }
        assertEquals(0,budget.used());
    }
}
