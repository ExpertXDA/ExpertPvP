package dev.expertpvp.replay.independent.p4;

import dev.expertpvp.replay.capture.platform.NativeHumanoidAnimationV1;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.SceneSnapshot;
import dev.expertpvp.replay.render.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Literal bracketed native-sample expectations; not proof of native shader/model pixels. */
final class IndependentP4ActorFramesTest {
    private static final TrackRef TRACK=new TrackRef(9,1);
    private static final EntityFields INITIAL=fields(1_000_000);
    private static final EntitySpawn SPAWN=new EntitySpawn(TRACK,1,1,9,new UUID(3,4),INITIAL);
    private static EntityFields fields(long age){return new EntityFields(new Position(0,0,0),new Rotation(0,0),new BodyHead(0,0),null,Pose.STANDING,0,new Bounds(-.3f,0,-.3f,.3f,1.8f,.3f),1f,age,null,0L);}
    private static SceneSnapshot scene(long time,long sequence,long tick,float walk,float speed,float swing,float death,List<GapEvent> gaps,long teleport){
        var animations=List.of(new Animation(AnimationChannel.SWING,time,0,swing,Hand.MAIN,null,null,null,null),new Animation(AnimationChannel.DEATH,time,0,death,Hand.NONE,null,null,null,null));
        var entity=new EntityState(SPAWN,fields(time),Map.of(),animations,teleport==0?null:new AbsolutePose(0,64,0,0,0,0,0),teleport,new Stamp(time,sequence,tick));
        var visual=new VisualEvent(VisualScope.TRACK,TRACK,null,null,NativeHumanoidAnimationV1.encode(time,tick,walk,speed));
        return new SceneSnapshot(new Stamp(time,sequence,tick),new EpochBegin(1,"minecraft:overworld",0,64,0,Reason.MANUAL,null),null,Map.of(),Map.of(TRACK,entity),List.of(),List.of(visual),gaps,0);
    }
    private static RenderSceneLease lease(SceneSnapshot before,SceneSnapshot after,Stamp selected){return new RenderSceneLease(before,after,selected,Map.of(),Map.of(1,new TypeDefinition(1,"minecraft:player","expertpvp:player",1,31)),Map.of(),0,64,0,()->{});}

    @Test void bracketedWalkAgeAndAdjacentSwingWrapHaveLiteralMidpointWithoutAnticipatingDeath(){
        var before=scene(1_000_000,100,20,8,.4f,.8f,0,List.of(),0);
        var after=scene(1_050_000,200,21,10,.8f,.2f,.25f,List.of(),0);
        var selected=new Stamp(1_025_000,Long.MAX_VALUE,Long.MAX_VALUE);var flags=new HashSet<String>();
        try(var lease=lease(before,after,selected)){
            var frame=ReplayActorAnimation.frames(lease,selected,flags).get(TRACK);
            assertNotNull(frame);assertTrue(frame.interpolated());
            assertEquals(9,frame.walkPosition(),.000001f);assertEquals(.6f,frame.walkSpeed(),.000001f);
            assertEquals(20.5f,frame.ageInTicks(),.000001f);assertEquals(0,frame.swingPhase(),.000001f);
            assertEquals(Hand.MAIN,frame.swingHand());assertEquals(0,frame.deathTicks(),.000001f);
        }
    }

    @Test void nativeWalkSpeedIsClampedAtOneAndAlreadyObservedPositiveDeathInterpolates(){
        var before=scene(1_000_000,100,20,8,2,.2f,.1f,List.of(),0);
        var after=scene(1_050_000,200,21,10,4,.4f,.2f,List.of(),0);
        var selected=new Stamp(1_025_000,Long.MAX_VALUE,Long.MAX_VALUE);
        try(var lease=lease(before,after,selected)){
            var frame=ReplayActorAnimation.frames(lease,selected,new HashSet<>()).get(TRACK);
            assertEquals(1,frame.walkSpeed());assertEquals(3,frame.deathTicks(),.000001f);
            assertEquals(.3f,frame.swingPhase(),.000001f);
        }
    }

    @Test void missingLongGapAndTeleportCannotBecomeApparentlyKnownNativeInterpolation(){
        var before=scene(1_000_000,100,20,8,.4f,.2f,0,List.of(),0);
        var selected=new Stamp(1_025_000,Long.MAX_VALUE,Long.MAX_VALUE);
        var gap=new GapEvent(GapScope.ALL,null,null,null,1_010_000L,1_020_000L,101L,102L,Reason.EVENT_OVERFLOW,Quality.PARTIAL);
        for(var after:List.of(scene(1_200_000,200,24,10,.8f,.4f,0,List.of(),0),scene(1_050_000,200,21,10,.8f,.4f,0,List.of(gap),0),scene(1_050_000,200,21,10,.8f,.4f,0,List.of(),150))){
            var flags=new HashSet<String>();try(var lease=lease(before,after,selected)){
                assertTrue(ReplayActorAnimation.frames(lease,selected,flags).isEmpty());assertFalse(flags.isEmpty());
            }
        }
        try(var lease=lease(before,null,selected)){
            assertTrue(ReplayActorAnimation.frames(lease,selected,new HashSet<>()).isEmpty());
        }
    }
}
