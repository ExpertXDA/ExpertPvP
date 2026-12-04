package dev.expertpvp.replay.render;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.SceneSnapshot;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RecordedActorInterpolationTest {
    private static final TrackRef TRACK=new TrackRef(1,0);
    private static final EpochBegin EPOCH=new EpochBegin(1,"minecraft:overworld",0,0,0,Reason.MATCH_START,1L);
    private static final EntitySpawn SPAWN=new EntitySpawn(TRACK,1,1,5,UUID.fromString("00000000-0000-0000-0000-000000000001"),fields(0));
    private static EntityFields fields(int x){return new EntityFields(new Position(x*4096,0,0),new Rotation(0,0),new BodyHead(0,0),null,Pose.STANDING,null,null,1f,0L,null,0L);}
    private static SceneSnapshot scene(long cursor,int x,long sampleTime,long teleport,List<GapEvent> gaps){
        var entity=new EntityState(SPAWN,fields(x),Map.of(),List.of(),null,teleport,new Stamp(sampleTime,sampleTime/1000+1,sampleTime/50_000));
        return new SceneSnapshot(new Stamp(cursor,1000,cursor/50_000),EPOCH,1L,Map.of(),Map.of(TRACK,entity),List.of(),List.of(),gaps,0);
    }
    private static RenderSceneLease lease(SceneSnapshot a,SceneSnapshot b,long from,long to,AtomicInteger released){
        return new RenderSceneLease(a,b,new Stamp(175_000,1000,3),Map.of(),Map.of(),Map.of(),0,0,0,
            Map.of(TRACK,new Stamp(from,1,2)),Map.of(TRACK,new Stamp(to,2,4)),"0".repeat(64),"1".repeat(64),released::incrementAndGet);
    }
    @Test void actualSourceSampleClocksDetermineFractionInsteadOfSelectedSnapshotCursor(){
        var a=scene(175_000,0,100_000,0,List.of());var b=scene(200_000,4,200_000,0,List.of());
        try(var lease=lease(a,b,100_000,200_000,new AtomicInteger())){
            var flags=new HashSet<String>();var pose=RecordedActorInterpolation.pose(lease,TRACK,new Stamp(175_000,1000,3),flags).orElseThrow();
            assertEquals(3,pose.x(),1e-10);assertFalse(flags.contains("APPROXIMATE_SPATIAL_SAMPLE_TIME"));
        }
    }
    @Test void teleportGapAndLongStaleSampleNeverBecomeInventedMotion(){
        var a=scene(150_000,0,100_000,0,List.of());var b=scene(200_000,4,200_000,9,List.of());
        try(var lease=lease(a,b,100_000,200_000,new AtomicInteger())){assertEquals(0,RecordedActorInterpolation.pose(lease,TRACK,new Stamp(175_000,1000,3),new HashSet<>()).orElseThrow().x());}
        var gap=new GapEvent(GapScope.TRACK,null,null,TRACK,125_000,null,null,null,Reason.EVENT_OVERFLOW,Quality.PARTIAL);
        b=scene(200_000,4,200_000,0,List.of(gap));
        try(var lease=lease(a,b,100_000,200_000,new AtomicInteger())){assertEquals(0,RecordedActorInterpolation.pose(lease,TRACK,new Stamp(175_000,1000,3),new HashSet<>()).orElseThrow().x());}
        b=scene(10_000_000,4,10_000_000,0,List.of());
        try(var lease=lease(a,b,100_000,10_000_000,new AtomicInteger())){
            var flags=new HashSet<String>();assertEquals(0,RecordedActorInterpolation.pose(lease,TRACK,new Stamp(5_000_000,1000,3),flags).orElseThrow().x());assertTrue(flags.contains("SPATIAL_SAMPLE_GAP_HOLD"));
        }
    }
    @Test void oneSceneLeaseReleaseAndProvidedHashDoNotCallAnIoOwnerTwice(){
        var released=new AtomicInteger();var a=scene(175_000,0,100_000,0,List.of());var lease=lease(a,scene(200_000,4,200_000,0,List.of()),100_000,200_000,released);
        assertEquals("0".repeat(64),lease.beforeHash());lease.close();lease.close();assertEquals(1,released.get());assertTrue(lease.closed());
    }
}
