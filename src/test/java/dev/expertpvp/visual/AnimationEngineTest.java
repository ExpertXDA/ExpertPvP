package dev.expertpvp.visual;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AnimationEngineTest {
    @Test void cubicProgressIsBasedOnWallTimeAndHasIntermediateFrames(){
        var a=new AnimationEngine.Channel();a.reset(0);
        assertEquals(0,a.update(1,0,.2,true));
        float halfway=a.update(1,100_000_000,.2,true);
        assertTrue(halfway>0&&halfway<1);assertEquals(.875f,halfway,.001);
        assertEquals(1,a.update(1,200_000_000,.2,true));
    }
    @Test void interruptionsStayContinuousAndBoundedUnderUnstableFrameTimes(){
        var channel=new AnimationEngine.Channel();channel.reset(0);channel.update(1,0,.12,true);
        float before=channel.update(1,50_000_000,.12,true);
        assertEquals(before,channel.update(0,50_000_000,.14,true));
        for(int i=0;i<1000;i++){
            float value=channel.update(i%2,50_000_000L+i*1_000_000L,.1,true);
            assertTrue(Float.isFinite(value)&&value>=0&&value<=1);
        }
        assertEquals(0,channel.update(0,2_000_000_000L,.1,false));
    }
    @Test void extraRenderSamplesCannotChangeAnimationSpeed(){
        var a=new AnimationEngine.Channel();var b=new AnimationEngine.Channel();a.reset(0);b.reset(0);
        a.update(1,0,.2,true);b.update(1,0,.2,true);
        for(int i=1;i<100;i++)a.update(1,i*1_000_000L,.2,true);
        assertEquals(a.update(1,100_000_000,.2,true),b.update(1,100_000_000,.2,true));
    }
}
