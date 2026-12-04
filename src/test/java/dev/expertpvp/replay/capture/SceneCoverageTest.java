package dev.expertpvp.replay.capture;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.*;
import dev.expertpvp.replay.storage.EprjWire;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

final class SceneCoverageTest {
    @Test void outsideUnknownAndKnownAirRemainDistinctAfterCowCheckpointRestore()throws Exception{
        SectionPos inside=new SectionPos(-1,4,-1),outside=new SectionPos(99,4,99);Map<Long,SectionPage> pages=new HashMap<>();
        SectionPage empty=EprjWire.pageWithDigest(new SectionPage(1,List.of(),0,Bytes.EMPTY,KnownMaskMode.EMPTY,Bytes.EMPTY,Bytes.EMPTY,Bytes.EMPTY,null,List.of(),Bytes.EMPTY));pages.put(1L,empty);
        SceneMaterializer model=new SceneMaterializer(pages::get);EpochBegin epoch=new EpochBegin(1,"minecraft:overworld",0,64,0,Reason.MANUAL,1L);
        model.accept(new TimedEvent(new Stamp(0,1,0),epoch));
        model.accept(new TimedEvent(new Stamp(0,2,0),new VisualEvent(VisualScope.EPOCH,null,null,1L,CaptureBoundsV1.encode(-1,4,-1))));
        model.accept(new TimedEvent(new Stamp(0,3,0),new SectionState(1,inside,1,1,0,3,0,null,Coverage.UNKNOWN,Reason.UNSPECIFIED,Fidelity.PARTIAL_COVERAGE.bit())));
        model.accept(new TimedEvent(new Stamp(1,4,1),new BlockChange(1,inside,1,0,0,1,Provenance.CLIENT_OBSERVED,null)));
        assertCoverage(model.snapshot(),inside,outside);
        var exported=model.exportCheckpoint(section->{try{SectionPage page=EprjWire.pageWithDigest(SceneMaterializer.packPage(section,2));pages.put(page.pageId(),page);return page;}catch(Exception ex){throw new IllegalStateException(ex);}});
        model.restore(exported.checkpoint());assertCoverage(model.snapshot(),inside,outside);
    }
    @Test void unloadedInsideAndMissingBoundsRemainUnknownRatherThanAirOrInventedOutside(){
        EpochBegin epoch=new EpochBegin(1,"minecraft:overworld",0,64,0,Reason.MANUAL,null);Stamp stamp=new Stamp(0,1,0);SectionPos inside=new SectionPos(0,4,0),outside=new SectionPos(99,4,99);
        SceneSnapshot noBounds=new SceneSnapshot(stamp,epoch,null,Map.of(),Map.of(),List.of(),List.of(),List.of(),0);
        assertEquals(Coverage.UNKNOWN,SceneCoverage.section(noBounds,outside));assertEquals(0,SceneCoverage.cell(noBounds,outside,0).stateId());
        SceneSnapshot bounded=new SceneSnapshot(stamp,epoch,null,Map.of(),Map.of(),List.of(),List.of(new VisualEvent(VisualScope.EPOCH,null,null,1L,CaptureBoundsV1.encode(0,4,0))),List.of(),0);
        assertEquals(Coverage.UNKNOWN,SceneCoverage.section(bounded,inside));assertEquals(Coverage.OUTSIDE_CAPTURE,SceneCoverage.section(bounded,outside));assertFalse(SceneCoverage.cell(bounded,inside,0).knownAir());
    }
    private static void assertCoverage(SceneSnapshot scene,SectionPos inside,SectionPos outside){
        assertEquals(Coverage.OUTSIDE_CAPTURE,SceneCoverage.section(scene,outside));assertEquals(0,SceneCoverage.cell(scene,outside,0).stateId());assertFalse(SceneCoverage.cell(scene,outside,0).knownAir());
        assertEquals(Coverage.UNKNOWN,SceneCoverage.cell(scene,inside,1).coverage());assertEquals(0,SceneCoverage.cell(scene,inside,1).stateId());assertFalse(SceneCoverage.cell(scene,inside,1).knownAir());
        assertEquals(Coverage.KNOWN,SceneCoverage.cell(scene,inside,0).coverage());assertEquals(1,SceneCoverage.cell(scene,inside,0).stateId());assertTrue(SceneCoverage.cell(scene,inside,0).knownAir());
    }
}
