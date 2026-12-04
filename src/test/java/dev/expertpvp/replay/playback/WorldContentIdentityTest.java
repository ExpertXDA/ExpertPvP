package dev.expertpvp.replay.playback;

import dev.expertpvp.replay.model.EprjModel.*;
import static dev.expertpvp.replay.model.EprjModel.COMBAT_OBSERVATION_ADAPTER;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

final class WorldContentIdentityTest {
    private static final UUID FILE=new UUID(13,17);
    private static final SectionPos A=new SectionPos(-1,4,0),B=new SectionPos(0,4,0);
    private static SceneSnapshot.Section section(SectionPos pos,int state){
        var page=new SectionPage(1,List.of(state),0,Bytes.EMPTY,KnownMaskMode.FULL,Bytes.EMPTY,Bytes.EMPTY,Bytes.EMPTY,null,List.of(),new Bytes(new byte[32]));
        return new SceneSnapshot.Section(new SectionState(1,pos,1,1,0,1,0,null,Coverage.KNOWN,Reason.UNSPECIFIED,0),page,SectionCells.filled(state),false);
    }
    private static SceneSnapshot scene(Stamp stamp,Map<SectionPos,SceneSnapshot.Section> sections,Map<TrackRef,EntityState> actors){
        return new SceneSnapshot(stamp,new EpochBegin(1,"minecraft:overworld",0,64,0,Reason.MATCH_START,null),null,sections,actors,List.of(),List.of(),List.of(),0);
    }
    @Test void actorOnlyProgressAndNewCowRootsDoNotInvalidateWorldMeshes(){
        var first=scene(new Stamp(0,1,0),Map.of(A,section(A,2),B,section(B,3)),Map.of());
        var track=new TrackRef(7,1);var fields=new EntityFields(new Position(8192,0,0),new Rotation(0,0),new BodyHead(0,0),null,null,null,null,null,null,null,null);
        var spawn=new EntitySpawn(track,1,1,3,new UUID(2,4),fields);
        var later=scene(new Stamp(100_000,50,2),Map.of(A,section(A,2),B,section(B,3)),Map.of(track,new EntityState(spawn,fields,Map.of(),List.of(),null,0,new Stamp(100_000,50,2))));
        assertNotEquals(first.canonicalHash(),later.canonicalHash());
        assertEquals(WorldContentIdentity.compute(FILE,first),WorldContentIdentity.compute(FILE,later));
    }
    @Test void movingCaptureBoundsDoNotFlushUnchangedSectionMeshes(){
        var base=scene(new Stamp(0,1,0),Map.of(A,section(A,2),B,section(B,3)),Map.of());
        var first=new SceneSnapshot(base.stamp(),base.epoch(),null,base.sections(),Map.of(),List.of(),List.of(new VisualEvent(VisualScope.EPOCH,null,null,1L,dev.expertpvp.replay.capture.CaptureBoundsV1.encode(0,4,0))),List.of(),0);
        var moved=new SceneSnapshot(new Stamp(100,2,1),base.epoch(),null,base.sections(),Map.of(),List.of(),List.of(new VisualEvent(VisualScope.EPOCH,null,null,1L,dev.expertpvp.replay.capture.CaptureBoundsV1.encode(1,4,0))),List.of(),0);
        assertNotEquals(first.canonicalHash(),moved.canonicalHash());
        assertEquals(WorldContentIdentity.compute(FILE,first),WorldContentIdentity.compute(FILE,moved));
        var newEpoch=new SceneSnapshot(moved.stamp(),new EpochBegin(2,"minecraft:the_nether",0,64,0,Reason.WORLD_CHANGE,null),null,Map.of(),Map.of(),List.of(),List.of(),List.of(),0);
        assertNotEquals(WorldContentIdentity.compute(FILE,first).headerHash(),WorldContentIdentity.compute(FILE,newEpoch).headerHash());
    }
    @Test void combatInputMetadataNeverInvalidatesBlockMeshesButUnknownWorldMetadataStillDoes(){
        var base=scene(new Stamp(0,1,0),Map.of(A,section(A,2),B,section(B,3)),Map.of());
        java.util.function.BiFunction<String,Integer,SceneSnapshot> withVisual=(key,value)->new SceneSnapshot(base.stamp(),base.epoch(),null,base.sections(),Map.of(),List.of(),List.of(new VisualEvent(VisualScope.EPOCH,null,null,1L,new VisualAttachment(key,1,new OpaqueVisual(new Bytes(new byte[]{value.byteValue()}))))),List.of(),0);
        var first=withVisual.apply(COMBAT_OBSERVATION_ADAPTER,1);var later=withVisual.apply(COMBAT_OBSERVATION_ADAPTER,2);
        assertNotEquals(first.canonicalHash(),later.canonicalHash());assertEquals(WorldContentIdentity.compute(FILE,first),WorldContentIdentity.compute(FILE,later));
        assertNotEquals(WorldContentIdentity.compute(FILE,withVisual.apply("expertpvp:unknown_world_metadata",1)).headerHash(),WorldContentIdentity.compute(FILE,withVisual.apply("expertpvp:unknown_world_metadata",2)).headerHash());
    }
    @Test void changedSectionAndRecordingIdentityHaveSeparateInvalidationKeys(){
        var first=WorldContentIdentity.compute(FILE,scene(new Stamp(0,1,0),Map.of(A,section(A,2),B,section(B,3)),Map.of()));
        var changed=WorldContentIdentity.compute(FILE,scene(new Stamp(100,2,1),Map.of(A,section(A,4),B,section(B,3)),Map.of()));
        assertEquals(first.headerHash(),changed.headerHash());assertEquals(first.sections().get(B),changed.sections().get(B));assertNotEquals(first.sections().get(A),changed.sections().get(A));assertNotEquals(first.hash(),changed.hash());
        var anotherFile=WorldContentIdentity.compute(new UUID(13,18),scene(new Stamp(0,1,0),Map.of(A,section(A,2),B,section(B,3)),Map.of()));
        assertNotEquals(first.headerHash(),anotherFile.headerHash());assertEquals(first.sections(),anotherFile.sections());
    }
    @Test void sectionGapInvalidatesOnlyAffectedSectionWhileGlobalGapInvalidatesHeader(){
        var base=scene(new Stamp(0,1,0),Map.of(A,section(A,2),B,section(B,3)),Map.of());
        var gap=new GapEvent(GapScope.SECTION,null,new SectionRef(1,A,1),null,100,null,null,null,Reason.QUEUE_OVERFLOW,Quality.PARTIAL);
        var local=new SceneSnapshot(new Stamp(100,2,1),base.epoch(),null,base.sections(),Map.of(),List.of(),List.of(),List.of(gap),0);
        var first=WorldContentIdentity.compute(FILE,base);var changed=WorldContentIdentity.compute(FILE,local);
        assertEquals(first.headerHash(),changed.headerHash());assertEquals(first.sections().get(B),changed.sections().get(B));assertNotEquals(first.sections().get(A),changed.sections().get(A));
        var all=new GapEvent(GapScope.ALL,null,null,null,100,null,null,null,Reason.QUEUE_OVERFLOW,Quality.PARTIAL);
        var global=new SceneSnapshot(local.stamp(),base.epoch(),null,base.sections(),Map.of(),List.of(),List.of(),List.of(all),0);
        assertNotEquals(first.headerHash(),WorldContentIdentity.compute(FILE,global).headerHash());
    }
}
