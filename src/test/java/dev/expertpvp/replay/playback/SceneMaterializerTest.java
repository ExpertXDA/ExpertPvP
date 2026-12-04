package dev.expertpvp.replay.playback;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.EprjWire;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class SceneMaterializerTest {
    static final SectionPos NEGATIVE=new SectionPos(-1,-4,-2);
    static final TrackRef PLAYER=new TrackRef(1,0);
    static Stamp stamp(long time,long sequence){return new Stamp(time,sequence,time/50_000);}
    static TimedEvent event(long time,long sequence,Event value){return new TimedEvent(stamp(time,sequence),value);}
    static EpochBegin epoch(long id){return new EpochBegin(id,"minecraft:overworld",-16,-64,-32,Reason.MATCH_START,1L);}
    static SectionPage page(long id,int state){
        if(state==0)return new SectionPage(id,List.of(),0,Bytes.EMPTY,KnownMaskMode.EMPTY,Bytes.EMPTY,Bytes.EMPTY,Bytes.EMPTY,null,List.of(),new Bytes(new byte[32]));
        return new SectionPage(id,List.of(state),0,Bytes.EMPTY,KnownMaskMode.FULL,Bytes.EMPTY,Bytes.EMPTY,Bytes.EMPTY,null,List.of(),new Bytes(new byte[32]));
    }
    static SectionState assignment(long pageId,long incarnation,long time,long seq,Coverage coverage){
        return new SectionState(1,NEGATIVE,incarnation,pageId,time,seq,time,null,coverage,Reason.UNSPECIFIED,0);
    }
    static EntityFields fields(int xQ,int yaw,Pose pose){
        return new EntityFields(new Position(xQ,4096,-4096),new Rotation(yaw,0),new BodyHead(yaw,65535),new Velocity(0,0,0),pose,0,
            new Bounds(-.3f,0,-.3f,.3f,1.8f,.3f),1f,0L,null,0L);
    }
    static SceneMaterializer base(Map<Long,SectionPage> pages){
        var state=new SceneMaterializer(pages::get);state.accept(event(0,1,epoch(1)));
        state.accept(event(0,2,assignment(1,1,0,2,Coverage.KNOWN)));return state;
    }
    @Test void sameTickChangesKeepSequenceAndSnapshotsAreImmutable(){
        Map<Long,SectionPage> pages=new HashMap<>();pages.put(1L,page(1,2));var state=base(pages);
        var before=state.snapshot();
        state.accept(event(50_000,3,new BlockChange(1,NEGATIVE,1,17,2,1,Provenance.CLIENT_OBSERVED,null)));
        var air=state.snapshot();
        state.accept(event(50_000,4,new BlockChange(1,NEGATIVE,1,17,1,3,Provenance.SERVER_CONFIRMED,null)));
        assertEquals(2,before.sections().get(NEGATIVE).cells().stateAt(17));
        assertEquals(1,air.sections().get(NEGATIVE).cells().stateAt(17));
        assertEquals(3,state.snapshot().sections().get(NEGATIVE).cells().stateAt(17));
        assertThrows(UnsupportedOperationException.class,()->before.sections().clear());
        assertThrows(IllegalArgumentException.class,()->state.accept(event(50_000,4,new SectionUnload(1,NEGATIVE,1,Reason.CHUNK_UNLOAD))));
        assertThrows(IllegalStateException.class,state::snapshot);
    }
    @Test void maximumTickBurstUsesOneSectionCopyUntilPublication(){
        Map<Long,SectionPage> pages=new HashMap<>();pages.put(1L,page(1,2));var state=base(pages);
        var before=state.snapshot();
        for(int change=0;change<2048;change++){
            int index=change%1024,beforeState=change<1024?2:3,afterState=change<1024?3:4;
            state.accept(event(50_000,change+3,new BlockChange(1,NEGATIVE,1,index,beforeState,afterState,Provenance.SERVER_CONFIRMED,null)));
        }
        assertEquals(1,state.pendingSectionCopyCount());
        var after=state.snapshot();
        assertEquals(0,state.pendingSectionCopyCount());
        for(int index=0;index<2048;index++){
            assertEquals(2,before.sections().get(NEGATIVE).cells().stateAt(index));
            assertEquals(index<1024?4:2,after.sections().get(NEGATIVE).cells().stateAt(index));
        }
    }
    @Test void dirtyCheckpointRoundTripPreservesLogicalHashAndMetadata() throws Exception {
        Map<Long,SectionPage> pages=new HashMap<>();
        var lit=new SectionPage(1,List.of(2),0,Bytes.EMPTY,KnownMaskMode.FULL,Bytes.EMPTY,new Bytes(new byte[2048]),new Bytes(new byte[2048]),
            new BiomeData(List.of("minecraft:plains"),0,Bytes.EMPTY),List.of(),new Bytes(new byte[32]));pages.put(1L,lit);
        var state=base(pages);state.accept(event(100,3,new BlockChange(1,NEGATIVE,1,4095,2,3,Provenance.CLIENT_OBSERVED,null)));
        state.accept(event(200,4,new EntitySpawn(PLAYER,1,1,42,UUID.fromString("00000000-0000-0000-0000-000000000001"),fields(0,65500,Pose.STANDING))));
        state.accept(event(300,5,new EntityAppearance(PLAYER,Map.of(EquipmentSlot.MAINHAND,1,EquipmentSlot.OFFHAND,0))));
        state.accept(event(400,6,new EntityAnimation(PLAYER,new Animation(AnimationChannel.SWING,400,1000,.2f,Hand.MAIN,null,null,null,null))));
        String hash=state.snapshot().canonicalHash();
        var exported=state.exportCheckpoint(section->{
            var candidate=SceneMaterializer.packPage(section,2);
            try{return EprjWire.pageWithDigest(candidate);}catch(Exception ex){throw new IllegalStateException(ex);}
        });
        assertEquals(1,exported.materializedPages().size());pages.put(2L,exported.materializedPages().getFirst());
        var recovered=new SceneMaterializer(pages::get);recovered.restore(exported.checkpoint());
        assertEquals(hash,recovered.snapshot().canonicalHash());
        assertEquals(3,recovered.snapshot().sections().get(NEGATIVE).cells().stateAt(4095));
        assertEquals(lit.blockLight(),exported.materializedPages().getFirst().blockLight());
        assertFalse(recovered.snapshot().entities().get(PLAYER).equipment().containsKey(EquipmentSlot.OFFHAND));
    }
    @Test void gapCheckpointKeepsUnknownAndOnlyNewObservedCellsBecomeKnown() throws Exception {
        Map<Long,SectionPage> pages=new HashMap<>();pages.put(1L,page(1,2));var state=base(pages);
        state.accept(event(100,3,new GapEvent(GapScope.SECTION,null,new SectionRef(1,NEGATIVE,1),null,100,200L,null,null,Reason.QUEUE_OVERFLOW,Quality.PARTIAL)));
        assertFalse(state.snapshot().sections().get(NEGATIVE).cells().knownAt(17));
        state.accept(event(250,4,new BlockChange(1,NEGATIVE,1,17,2,3,Provenance.CLIENT_OBSERVED,null)));
        var exported=state.exportCheckpoint(section->{
            try{return EprjWire.pageWithDigest(SceneMaterializer.packPage(section,2));}catch(Exception ex){throw new IllegalStateException(ex);}
        });pages.put(2L,exported.materializedPages().getFirst());
        var recovered=new SceneMaterializer(pages::get);recovered.restore(exported.checkpoint());
        var cells=recovered.snapshot().sections().get(NEGATIVE).cells();assertEquals(3,cells.stateAt(17));assertFalse(cells.knownAt(18));
        assertEquals(state.snapshot().canonicalHash(),recovered.snapshot().canonicalHash());
        assertEquals(Coverage.UNKNOWN,recovered.snapshot().sections().get(NEGATIVE).assignment().coverage());
    }
    @Test void preGapKnownCheckpointCannotUpgradeHistoryButNewBaselineCan(){
        var pages=Map.of(1L,page(1,2));var state=base(pages);
        GapEvent gap=new GapEvent(GapScope.ALL,null,null,null,100,200L,null,null,Reason.EVENT_OVERFLOW,Quality.PARTIAL);
        var hostile=new Checkpoint(stamp(300,4),epoch(1),1L,List.of(assignment(1,1,0,2,Coverage.KNOWN)),List.of(),List.of(),List.of(),List.of(gap));
        state.restore(hostile);assertFalse(state.snapshot().sections().get(NEGATIVE).cells().knownAt(0));
        var valid=new Checkpoint(stamp(300,4),epoch(1),1L,List.of(assignment(1,1,250,3,Coverage.KNOWN)),List.of(),List.of(),List.of(),List.of(gap));
        state.restore(valid);assertTrue(state.snapshot().sections().get(NEGATIVE).cells().knownAt(0));
    }
    @Test void expiredTracksAndOldChunkIncarnationsRejectWithoutPublishing(){
        Map<Long,SectionPage> pages=Map.of(1L,page(1,2),2L,page(2,3));var state=base(pages);
        state.accept(event(100,3,assignment(2,2,100,3,Coverage.KNOWN)));
        assertThrows(IllegalArgumentException.class,()->state.accept(event(200,4,new BlockChange(1,NEGATIVE,1,0,2,1,Provenance.CLIENT_OBSERVED,null))));
        var tracks=new SceneMaterializer(pages::get);tracks.accept(event(0,1,epoch(1)));
        tracks.accept(event(100,2,new EntitySpawn(PLAYER,1,1,42,null,fields(0,0,Pose.STANDING))));
        tracks.accept(event(200,3,new EntityDespawn(PLAYER,Reason.CHUNK_UNLOAD)));
        TrackRef replacement=new TrackRef(2,1);tracks.accept(event(300,4,new EntitySpawn(replacement,1,1,42,null,fields(4096,0,Pose.CROUCHING))));
        assertTrue(tracks.snapshot().entities().containsKey(replacement));assertFalse(tracks.snapshot().entities().containsKey(PLAYER));
        assertThrows(IllegalArgumentException.class,()->tracks.accept(event(400,5,new EntitySample(PLAYER,fields(0,0,Pose.STANDING)))));
    }
    @Test void epochSwitchClearsWorldAndResidentsAndCapsAreEnforced(){
        Map<Long,SectionPage> pages=Map.of(1L,page(1,2));var state=base(pages);state.accept(event(100,3,epoch(2)));
        assertTrue(state.snapshot().sections().isEmpty());assertEquals(2,state.snapshot().epoch().epochId());
        var limited=new SceneMaterializer(pages::get,new SceneMaterializer.Limits(1,1,1,1,1,1024*1024));
        limited.accept(event(0,1,epoch(1)));limited.accept(event(0,2,assignment(1,1,0,2,Coverage.KNOWN)));
        var other=new SectionState(1,new SectionPos(1,1,1),1,1,100,3,100,null,Coverage.KNOWN,Reason.UNSPECIFIED,0);
        assertThrows(IllegalStateException.class,()->limited.accept(event(100,3,other)));
        assertThrows(IllegalStateException.class,limited::snapshot);
    }
}
