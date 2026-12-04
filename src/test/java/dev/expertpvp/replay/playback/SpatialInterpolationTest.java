package dev.expertpvp.replay.playback;

import dev.expertpvp.replay.model.EprjModel.*;
import org.junit.jupiter.api.Test;
import java.util.Map;
import static dev.expertpvp.replay.playback.SceneMaterializerTest.*;
import static org.junit.jupiter.api.Assertions.*;

class SpatialInterpolationTest {
    @Test void spatialChannelsUseShortestArcWhileDiscretePoseRemainsAtItsTimestamp(){
        var state=new SceneMaterializer(id->null);state.accept(event(0,1,epoch(1)));
        state.accept(event(0,2,new EntitySpawn(PLAYER,1,1,42,null,fields(0,ReplayMath.yawUnits(359),Pose.STANDING))));var a=state.snapshot();
        state.accept(event(1_000_000,3,new EntitySample(PLAYER,fields(4096,ReplayMath.yawUnits(1),Pose.CROUCHING))));var b=state.snapshot();
        var mid=SpatialInterpolation.between(a,b,PLAYER,stamp(500_000,2)).orElseThrow();
        assertEquals(-15.5,mid.x(),1e-12);assertEquals(0,mid.yaw(),.01);
        assertEquals(Pose.STANDING,a.entities().get(PLAYER).fields().pose());assertEquals(Pose.CROUCHING,b.entities().get(PLAYER).fields().pose());
    }
    @Test void teleportGapEpochAndLifetimeBoundariesNeverInterpolate(){
        var state=new SceneMaterializer(id->null);state.accept(event(0,1,epoch(1)));
        state.accept(event(0,2,new EntitySpawn(PLAYER,1,1,42,null,fields(0,0,Pose.STANDING))));var a=state.snapshot();
        state.accept(event(1_000_000,3,new EntityTeleport(PLAYER,new AbsolutePose(100,64,100,100,0,100,200))));var teleport=state.snapshot();
        assertFalse(SceneSnapshot.canInterpolate(a,teleport,PLAYER));
        assertEquals(-16,SpatialInterpolation.between(a,teleport,PLAYER,stamp(500_000,2)).orElseThrow().x());
        assertEquals(100,SpatialInterpolation.pose(teleport,PLAYER).orElseThrow().x());
        state.accept(event(2_000_000,4,new GapEvent(GapScope.TRACK,null,null,PLAYER,2_000_000,null,null,null,Reason.EVENT_OVERFLOW,Quality.PARTIAL)));
        var gap=state.snapshot();assertTrue(SpatialInterpolation.pose(gap,PLAYER).isEmpty());assertFalse(SceneSnapshot.canInterpolate(teleport,gap,PLAYER));
        state.accept(event(3_000_000,5,epoch(2)));assertFalse(SceneSnapshot.canInterpolate(a,state.snapshot(),PLAYER));
    }
    @Test void animationProgressDependsOnlyOnSelectedTime(){
        var swing=new Animation(AnimationChannel.SWING,100,1000,.1f,Hand.MAIN,null,null,null,null);
        double expected=SpatialInterpolation.animationPhase(swing,600);
        for(int fps:new int[]{30,60,144}){for(int i=0;i<fps*3;i++)SpatialInterpolation.animationPhase(swing,i*1_000_000L/fps);assertEquals(expected,SpatialInterpolation.animationPhase(swing,600));}
    }
}
