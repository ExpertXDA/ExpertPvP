package dev.expertpvp.replay.player;

import dev.expertpvp.replay.model.EprjModel.Stamp;
import dev.expertpvp.replay.storage.ByteBudget;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class PlaybackClockTest {
    @Test void speedsUseIndependentElapsedTimeAndPauseDoesNotAccumulateHiddenTime(){
        for(double speed:new double[]{.1,.5,1,2,4}){var clock=new PlaybackClock();clock.range(0,20_000_000);clock.speed(speed);clock.paused(false);clock.advance(0);clock.advance(2_000_000_000L);assertEquals((long)(2_000_000*speed),clock.timeUs());clock.paused(true);clock.advance(20_000_000_000L);clock.advance(30_000_000_000L);assertEquals((long)(2_000_000*speed),clock.timeUs());}
    }
    @Test void fractionalTimeIsRetainedAndPlaybackStopsAtRealEndWithoutP0Loop(){var clock=new PlaybackClock();clock.range(17,19);clock.speed(.1);clock.paused(false);for(int step=0;step<=20;step++)clock.advance(step*1000L);assertEquals(19,clock.timeUs());assertTrue(clock.paused());clock.seek(0);assertEquals(17,clock.timeUs());clock.seek(Long.MAX_VALUE);assertEquals(19,clock.timeUs());}
    @Test void stepPreservesSameTimestampEventOrderAndReleasesPrimitiveIndex()throws Exception{
        ByteBudget budget=new ByteBudget(1024*1024);try(var index=new ObservedTickIndex(budget)){
            index.accept(new Stamp(100,1,40));index.accept(new Stamp(100,2,40));index.accept(new Stamp(100,3,41));index.accept(new Stamp(200,4,42));
            assertEquals(3,index.size());assertEquals(new Stamp(100,2,40),index.get(0));assertEquals(new Stamp(100,3,41),index.next(new Stamp(100,2,40)).orElseThrow());assertEquals(new Stamp(200,4,42),index.next(new Stamp(100,Long.MAX_VALUE,Long.MAX_VALUE)).orElseThrow());
            assertTrue(index.next(new Stamp(200,4,42)).isEmpty());assertTrue(budget.used()>0);
        }assertEquals(0,budget.used());
    }
}
