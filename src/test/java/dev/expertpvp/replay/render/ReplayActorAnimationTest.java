package dev.expertpvp.replay.render;

import dev.expertpvp.replay.capture.platform.NativeHumanoidAnimationV1;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.SceneSnapshot;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReplayActorAnimationTest {
    private static final TrackRef TRACK=new TrackRef(1,0);
    private static final EpochBegin EPOCH=new EpochBegin(1,"minecraft:overworld",0,0,0,Reason.MATCH_START,1L);
    private static final EntitySpawn SPAWN=new EntitySpawn(TRACK,1,1,7,null,fields(0));
    private static EntityFields fields(long age){return new EntityFields(new Position(0,0,0),new Rotation(0,0),new BodyHead(0,0),null,Pose.STANDING,0,null,1f,age,null,0L);}
    private static SceneSnapshot scene(long cursor,long sampled,long tick,float walk,float speed,float swing,float death,long age,long teleport,List<GapEvent> gaps){
        var animations=List.of(new Animation(AnimationChannel.SWING,sampled,0,swing,Hand.MAIN,null,null,null,null),
            new Animation(AnimationChannel.DEATH,sampled,0,death,Hand.NONE,null,null,null,null));
        var entity=new EntityState(SPAWN,fields(age),Map.of(),animations,null,teleport,new Stamp(sampled,tick*10,tick));
        var visual=new VisualEvent(VisualScope.TRACK,TRACK,null,null,NativeHumanoidAnimationV1.encode(sampled,tick,walk,speed));
        return new SceneSnapshot(new Stamp(cursor,1000,Math.max(tick,cursor/50_000)),EPOCH,1L,Map.of(),Map.of(TRACK,entity),List.of(),List.of(visual),gaps,0);
    }
    private static RenderSceneLease lease(SceneSnapshot a,SceneSnapshot b){return new RenderSceneLease(a,b,a.stamp(),Map.of(),Map.of(1,new TypeDefinition(1,"minecraft:player","expertpvp:player",1,63)),Map.of(),0,0,0,"0".repeat(64),"1".repeat(64),()->{});}
    @Test void actualNativeSampleTimesDriveSmoothRawWalkAgeAndSwingEvenWithSyntheticSceneCursor(){
        var a=scene(175_000,100_000,2,10,.25f,.2f,0,1_000_000,0,List.of());
        var b=scene(200_000,200_000,4,14,1.75f,.8f,0,1_100_000,0,List.of());
        try(var lease=lease(a,b)){
            var selected=new Stamp(175_000,1000,3);var flags=new HashSet<String>();
            var frame=ReplayActorAnimation.frames(lease,selected,flags).get(TRACK);
            assertEquals(13,frame.walkPosition());assertEquals(1,frame.walkSpeed());assertEquals(21.5,frame.ageInTicks());assertEquals(.65,frame.swingPhase(),1e-6);assertEquals(0f,frame.deathTicks().floatValue());assertTrue(frame.interpolated());
            assertEquals(frame,ReplayActorAnimation.frames(lease,selected,new HashSet<>()).get(TRACK));
            assertFalse(flags.contains("APPROXIMATE_NATIVE_ANIMATION_SAMPLE_HOLD"));
        }
    }
    @Test void eventSequenceBoundaryDoesNotApplyTheFutureEndpointAndPauseIsIdempotent(){
        var a=scene(175_000,100_000,2,10,.25f,.2f,0,1_000_000,0,List.of());var b=scene(200_000,200_000,4,14,.75f,.8f,0,1_100_000,0,List.of());
        try(var lease=lease(a,b)){
            var flags=new HashSet<String>();assertTrue(ReplayActorAnimation.frames(lease,new Stamp(200_000,39,4),flags).isEmpty());assertTrue(flags.contains("ANIMATION_EVENT_BOUNDARY_HOLD"));
            var first=ReplayActorAnimation.frames(lease,new Stamp(200_000,40,4),new HashSet<>()).get(TRACK);
            assertEquals(14,first.walkPosition());assertFalse(first.interpolated());assertEquals(first,ReplayActorAnimation.frames(lease,new Stamp(200_000,40,4),new HashSet<>()).get(TRACK));
        }
    }
    @Test void teleportGapAndLongSampleIntervalsHoldInsteadOfInventingAnAnimationChain(){
        var a=scene(175_000,100_000,2,10,.25f,.2f,0,1_000_000,0,List.of());
        var teleport=scene(200_000,200_000,4,14,.75f,.8f,0,1_100_000,50,List.of());
        try(var lease=lease(a,teleport)){assertTrue(ReplayActorAnimation.frames(lease,new Stamp(175_000,1000,3),new HashSet<>()).isEmpty());}
        var gap=new GapEvent(GapScope.TRACK,null,null,TRACK,125_000,null,null,null,Reason.EVENT_OVERFLOW,Quality.PARTIAL);
        var broken=scene(200_000,200_000,4,14,.75f,.8f,0,1_100_000,0,List.of(gap));
        try(var lease=lease(a,broken)){assertTrue(ReplayActorAnimation.frames(lease,new Stamp(175_000,1000,3),new HashSet<>()).isEmpty());}
        var late=scene(300_000,300_000,6,18,.75f,.8f,0,1_200_000,0,List.of());
        try(var lease=lease(a,late)){assertTrue(ReplayActorAnimation.frames(lease,new Stamp(175_000,1000,3),new HashSet<>()).isEmpty());}
    }
    @Test void nativeSwingWrapRequiresAdjacentKnownTicksAndFutureDeathDoesNotStartEarly(){
        var a=scene(125_000,100_000,2,10,.25f,.8f,0,1_000_000,0,List.of());var b=scene(150_000,150_000,3,11,.75f,.1f,.1f,1_050_000,0,List.of());
        try(var lease=lease(a,b)){
            var frame=ReplayActorAnimation.frames(lease,new Stamp(125_000,1000,2),new HashSet<>()).get(TRACK);
            assertEquals(.95,frame.swingPhase(),1e-6);assertEquals(0f,frame.deathTicks().floatValue());
        }
        b=scene(200_000,200_000,4,0,.75f,.1f,.1f,1_100_000,0,List.of());
        try(var lease=lease(a,b)){
            var flags=new HashSet<String>();var frame=ReplayActorAnimation.frames(lease,new Stamp(150_000,1000,3),flags).get(TRACK);
            assertNull(frame.swingPhase());assertEquals(10,frame.walkPosition());assertTrue(flags.contains("APPROXIMATE_SWING_SAMPLE_HOLD"));assertTrue(flags.contains("NATIVE_WALK_RESET_HOLD"));
        }
    }
}
