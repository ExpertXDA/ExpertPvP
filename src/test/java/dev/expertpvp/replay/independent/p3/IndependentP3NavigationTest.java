package dev.expertpvp.replay.independent.p3;

import dev.expertpvp.analytics.AnalyticsModel.*;
import dev.expertpvp.modules.*;
import dev.expertpvp.timeline.TimelineStamp;
import org.junit.jupiter.api.Test;
import java.util.*;
import static dev.expertpvp.modules.MatchManifest.*;
import static dev.expertpvp.modules.KeyMomentNavigation.*;
import static org.junit.jupiter.api.Assertions.*;

/** Metadata-only resolver tests. Actual readable-file/seek/GUI proof belongs to the native harness. */
final class IndependentP3NavigationTest {
    private static final UUID MATCH=new UUID(1,1),OTHER=new UUID(1,2),FILE=new UUID(2,1),SECOND=new UUID(2,2);
    private static RoundRef round(UUID source,long id,long start,long end){return new RoundRef(source,id,start,end,"UNKNOWN","qa",1);}
    private static SegmentRef segment(UUID file,UUID source,long start,long end,long first,long last,boolean partial){return new SegmentRef(file,source,file+".eprj",start,end,first,last,partial,partial?"PARTIAL":"OBSERVED");}
    private static MatchManifest manifest(String operation,List<RoundRef> rounds,List<SegmentRef> segments){return new MatchManifest(new UUID(3,1),1,operation,rounds,segments,false,"");}
    private static KeyMoment marker(long time,Long source,Long round,MomentKind kind){return new KeyMoment(new UUID(4,time),new TimelineStamp(time,9000,180),round,kind,Quality.OBSERVED,Set.of(Provenance.MANUAL),null,source,Map.of(),"literal");}

    @Test void mark07_noRecordingReturnsDetailsWithoutInventingSeekFile(){
        var result=resolve(MATCH,marker(80,42L,1L,MomentKind.MIN_SELF_HP),null);assertEquals(Action.DETAILS,result.action());assertEquals(Reason.NO_MANIFEST,result.reason());assertNull(result.recordingId());assertNull(result.fileName());assertEquals(80,result.timeUs());
    }
    @Test void mark08_knownSourceReferenceWinsOverPostmatchEditSequenceAndNullStaysTimeOnly(){
        var original=marker(80,42L,1L,MomentKind.MANUAL);var view=manifest("RECORDED",List.of(round(MATCH,1,0,100)),List.of(segment(FILE,MATCH,0,100,1,100,false)));
        var exact=resolve(MATCH,original,view);assertTrue(exact.canSeek());assertEquals(42L,exact.eventSeq());assertEquals(80,exact.timeUs());assertEquals(FILE,exact.recordingId());assertEquals(FILE+".eprj",exact.fileName());assertEquals(9000,original.stamp().eventSeq());
        var byTime=resolve(MATCH,marker(80,null,1L,MomentKind.MANUAL),view);assertTrue(byTime.canSeek());assertNull(byTime.eventSeq(),"Manual edit sequence9000 must never be used as a raw replay event ref");
    }
    @Test void mark08_sourceSequenceDisambiguatesAdjacentPhysicalSegmentsButTimeOnlyDoesNotGuess(){
        var view=manifest("RECORDED",List.of(round(MATCH,1,0,300)),List.of(segment(FILE,MATCH,0,100,1,50,false),segment(SECOND,MATCH,100,300,51,100,true)));
        var exact=resolve(MATCH,marker(100,75L,1L,MomentKind.MANUAL),view);assertEquals(SECOND,exact.recordingId());assertTrue(exact.partial());assertEquals(75L,exact.eventSeq());
        var ambiguous=resolve(MATCH,marker(100,null,1L,MomentKind.MANUAL),view);assertFalse(ambiguous.canSeek());assertEquals(Reason.AMBIGUOUS_RECORDING,ambiguous.reason());
    }
    @Test void mark08_sameRoundNumberOnAnotherMatchCannotAliasTheSelectedRecording(){
        var view=manifest("MANUAL_MERGE",List.of(round(MATCH,1,0,100),round(OTHER,1,0,100)),List.of(segment(FILE,MATCH,0,100,1,100,false)));
        var result=resolve(OTHER,marker(80,42L,1L,MomentKind.MIN_SELF_HP),view);assertEquals(Reason.NO_RECORDING_FOR_SOURCE,result.reason());assertFalse(result.canSeek());
    }
    @Test void mark08_splitViewsCannotSeekAnExcludedRoundThroughTheirSharedFullPhysicalFile(){
        var view=manifest("MANUAL_SPLIT",List.of(round(MATCH,1,0,100)),List.of(segment(FILE,MATCH,0,300,1,100,false)));
        assertEquals(Reason.NO_SELECTED_ROUND,resolve(MATCH,marker(250,75L,2L,MomentKind.MIN_SELF_HP),view).reason());
        assertEquals(Reason.OUTSIDE_SELECTED_ROUNDS,resolve(MATCH,marker(250,null,null,MomentKind.MANUAL),view).reason());
        assertEquals(Reason.OUTSIDE_SELECTED_ROUNDS,resolve(MATCH,marker(150,42L,1L,MomentKind.MIN_SELF_HP),view).reason());
    }
    @Test void mark08_missingCaptureIntervalOrOutOfRangeSourceRefRemainExplicitUnavailable(){
        var view=manifest("RECORDED",List.of(round(MATCH,1,0,300)),List.of(segment(FILE,MATCH,0,100,1,50,false),segment(SECOND,MATCH,200,300,51,100,false)));
        assertEquals(Reason.OUTSIDE_RECORDED_INTERVAL,resolve(MATCH,marker(150,null,1L,MomentKind.MANUAL),view).reason());assertEquals(Reason.SOURCE_EVENT_OUTSIDE_RECORDED_INTERVAL,resolve(MATCH,marker(250,200L,1L,MomentKind.MANUAL),view).reason());
    }
    @Test void mark08_recordedMatchEndCanBeAfterLastRoundButEditedSelectionCannotExpandItsBounds(){
        var rounds=List.of(round(MATCH,1,0,100));var files=List.of(segment(FILE,MATCH,0,120,1,100,false));var end=marker(120,100L,null,MomentKind.MATCH_END);
        assertTrue(resolve(MATCH,end,manifest("RECORDED",rounds,files)).canSeek());
        for(String edit:List.of("MANUAL_SPLIT","MANUAL_MERGE"))assertEquals(Reason.OUTSIDE_SELECTED_ROUNDS,resolve(MATCH,end,manifest(edit,rounds,files)).reason());
    }
}
