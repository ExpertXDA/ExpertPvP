package dev.expertpvp.replay.playback;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PlaybackClockTest {
    @Test void sameElapsedTimeProducesSameTimeAcrossFrameSchedules(){
        for(double speed:new double[]{.1,.5,1,2,4})for(int fps:new int[]{30,60,144}){
            var clock=new PlaybackClock(100_000_000);clock.setSpeed(speed);clock.advance(0);
            for(int frame=1;frame<=fps*10;frame++)clock.advance(frame*10_000_000_000L/(fps*10));
            assertEquals(Math.round(10_000_000*speed),clock.timeUs(),"fps="+fps+" speed="+speed);
        }
    }
    @Test void pauseSeekStepAndEndAreIndependentOfWallTime(){
        var clock=new PlaybackClock(10_000);clock.advance(0);clock.advance(1_500_000);assertEquals(1500,clock.timeUs());
        clock.setPaused(true);clock.advance(1_000_000_000);clock.advance(2_000_000_000);assertEquals(1500,clock.timeUs());
        clock.seekUs(4000);clock.stepUs(-500);assertEquals(3500,clock.timeUs());assertTrue(clock.paused());
        clock.setPaused(false);clock.advance(0);clock.advance(100_000_000);assertEquals(10_000,clock.timeUs());assertTrue(clock.paused());
        clock.stepUs(Long.MIN_VALUE);assertEquals(0,clock.timeUs());clock.stepUs(Long.MAX_VALUE);assertEquals(10_000,clock.timeUs());
        assertThrows(IllegalArgumentException.class,()->clock.setSpeed(Double.NaN));assertThrows(IllegalArgumentException.class,()->clock.setSpeed(0));
    }
    @Test void largeStallCannotOverflowPositionAndBackwardsTimeRejects(){
        var clock=new PlaybackClock(Long.MAX_VALUE);clock.setSpeed(4);clock.advance(0);clock.advance(Long.MAX_VALUE);
        assertEquals(36_893_488_147_419_103L,clock.timeUs());
        assertThrows(IllegalArgumentException.class,()->clock.advance(0));
    }
}
