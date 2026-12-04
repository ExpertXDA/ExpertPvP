package dev.expertpvp.replay.independent.p3;

import dev.expertpvp.analytics.*;
import dev.expertpvp.timeline.TimelineStamp;
import org.junit.jupiter.api.Test;
import java.util.*;
import static dev.expertpvp.analytics.AnalyticsModel.*;
import static dev.expertpvp.replay.independent.p3.P3AnalyticsFixture.*;
import static org.junit.jupiter.api.Assertions.*;

final class IndependentP3KeyMomentTest {
    private static KeyMoment moment(MatchSummary summary,MomentKind kind){return summary.moments().stream().filter(event->event.kind()==kind).findFirst().orElseThrow();}

    @Test void mark01_roundBoundaryMarkersKeepExactSharedTimestampsRoundIdsAndSourceSequences(){
        var f=new P3AnalyticsFixture();f.endRound(500_000,Outcome.WIN);f.beginRound(700_000,2);var summary=f.finish(1_000_000);
        var starts=summary.moments().stream().filter(event->event.kind()==MomentKind.ROUND_START).toList();var ends=summary.moments().stream().filter(event->event.kind()==MomentKind.ROUND_END).toList();
        assertEquals(List.of(0L,700_000L),starts.stream().map(event->event.stamp().timeUs()).toList());assertEquals(List.of(500_000L,1_000_000L),ends.stream().map(event->event.stamp().timeUs()).toList());assertEquals(List.of(1L,2L),starts.stream().map(KeyMoment::roundId).toList());
        for(var marker:summary.moments())if(marker.kind()==MomentKind.ROUND_START||marker.kind()==MomentKind.ROUND_END){var source=summary.archive().events().stream().filter(event->Objects.equals(event.stamp().eventSeq(),marker.sourceEventSeq())).findFirst().orElseThrow();assertEquals(source.stamp(),marker.stamp());assertEquals(source.roundId(),marker.roundId());}
    }

    @Test void mark02_earliestObservedMinimumOwnHpIsStableAcrossRegeneration(){
        var f=new P3AnalyticsFixture();f.event(100_000,new SelfHealth(20,20,0));long first=f.event(200_000,new SelfHealth(7,20,0));f.event(300_000,new SelfHealth(7,20,0));var summary=f.finish(1_000_000);var minimum=moment(summary,MomentKind.MIN_SELF_HP);
        assertEquals(first,minimum.sourceEventSeq());assertEquals(200_000,minimum.stamp().timeUs());assertEquals(moment(AnalyticsCollector.regenerate(summary.archive(),MetricDefinitions.v1()),MomentKind.MIN_SELF_HP),minimum);
        var empty=new P3AnalyticsFixture().finish(1_000_000);assertTrue(empty.moments().stream().noneMatch(event->event.kind()==MomentKind.MIN_SELF_HP));
    }

    @Test void mark03_peakComboReferencesEvidenceEventAndNotItsEarlierAttackDispatch(){
        var f=new P3AnalyticsFixture();long lastAttack=0,lastHit=0;for(int n=1;n<=3;n++){lastAttack=f.attack(n*100_000L,true,1d,null);lastHit=f.hit(n*100_000L+10_000,lastAttack,HitOutcome.CONFIRMED);}var summary=f.finish(1_000_000);var combo=moment(summary,MomentKind.CONFIRMED_COMBO);
        assertEquals(lastHit,combo.sourceEventSeq());assertNotEquals(lastAttack,combo.sourceEventSeq());assertEquals(310_000,combo.stamp().timeUs());assertEquals(Quality.CONFIRMED,combo.quality());
    }

    @Test void mark04_pingRiseAndWindowUseLiteralThresholdAndConservativeObservedSpan(){
        var f=new P3AnalyticsFixture();f.event(100_000,new PingSample(20));long firstHigh=f.event(500_000,new PingSample(180));f.event(700_000,new PingSample(220));f.event(900_000,new PingSample(190));f.event(1_200_000,new PingSample(40));var summary=f.finish(2_000_000);
        var rise=moment(summary,MomentKind.PING_RISE);assertEquals(firstHigh,rise.sourceEventSeq());assertEquals(500_000,rise.stamp().timeUs());assertEquals(160d,rise.numbers().get("deltaMs"));
        var window=moment(summary,MomentKind.HIGH_PING_WINDOW);assertEquals(firstHigh,window.sourceEventSeq());assertEquals(500_000,window.stamp().timeUs());assertEquals(900_000L,window.rangeEndUs());assertEquals(150d,window.numbers().get("thresholdMs"));assertNotEquals(Quality.UNKNOWN,window.quality());assertFalse(window.provenance().isEmpty());
    }

    @Test void mark05_manualNoteUsesTargetMatchTimeAndStableSourceReferenceInsteadOfEditWallClock(){
        var f=new P3AnalyticsFixture();long source=f.event(200_000,new SelfHealth(7,20,0));var summary=f.finish(1_000_000);var index=new KeyMomentIndex(summary);var raw=List.copyOf(summary.archive().events());var edit=new TimelineStamp(2_000_000,1000,40);
        var changed=index.addManual(edit,200_000,source,1L,"Literal independent note");var note=changed.moments().stream().filter(event->event.kind()==MomentKind.MANUAL).findFirst().orElseThrow();assertEquals(200_000,note.stamp().timeUs());assertEquals(source,note.sourceEventSeq());assertEquals(1L,note.roundId());assertEquals("Literal independent note",note.note());assertEquals(edit,changed.edits().getFirst().stamp());
        assertEquals(raw,summary.archive().events());assertTrue(index.edits().isEmpty());assertTrue(index.moments().stream().noneMatch(event->event.kind()==MomentKind.MANUAL));assertEquals(note.eventId(),index.addManual(edit,200_000,source,1L,"Literal independent note").moments().stream().filter(event->event.kind()==MomentKind.MANUAL).findFirst().orElseThrow().eventId());
    }

    @Test void mark06_deleteManualNoteChangesOnlyEditIndexAndRetainsRawOrderingAndOtherStableMoments(){
        var f=new P3AnalyticsFixture();long source=f.event(200_000,new SelfHealth(7,20,0));var summary=f.finish(1_000_000);var raw=List.copyOf(summary.archive().events());var original=new KeyMomentIndex(summary);var added=original.addManual(new TimelineStamp(2_000_000,1000,40),200_000,source,1L,"remove me");UUID note=added.moments().stream().filter(event->event.kind()==MomentKind.MANUAL).findFirst().orElseThrow().eventId();
        var removed=added.removeManual(note,new TimelineStamp(3_000_000,1001,60));assertEquals(original.moments(),removed.moments());assertEquals(2,removed.edits().size());assertTrue(removed.edits().getLast().removed());assertEquals(raw,summary.archive().events());assertEquals(1,added.edits().size());
        var sorted=new ArrayList<>(removed.moments());sorted.sort(Comparator.comparing(KeyMoment::stamp).thenComparing(KeyMoment::eventId));assertEquals(sorted,removed.moments());
    }

    @Test void mark09_recordingOnlyIndexNeedsNoSummaryArchiveOrMetricReducerAndRejectsRankedMoments(){
        var start=new TimelineStamp(0,10,1);var end=new TimelineStamp(1_000_000,20,20);
        var boundary=new KeyMoment(new UUID(0,1),start,1L,MomentKind.ROUND_START,Quality.OBSERVED,Set.of(Provenance.SERVER_PROFILE),null,10L,Map.of(),"literal boundary");
        var index=KeyMomentIndex.navigationOnly(MATCH,start,end,List.of(boundary));assertEquals(List.of(boundary),index.moments());
        var edited=index.addManual(new TimelineStamp(2_000_000,21,40),0,10L,1L,"recording-only note");var note=edited.moments().stream().filter(moment->moment.kind()==MomentKind.MANUAL).findFirst().orElseThrow();assertEquals(index.moments(),edited.removeManual(note.eventId(),new TimelineStamp(3_000_000,22,60)).moments());
        var ranked=new KeyMoment(new UUID(0,2),start,1L,MomentKind.MIN_SELF_HP,Quality.OBSERVED,Set.of(Provenance.DERIVED),null,10L,Map.of("health",7d),"ranked");
        assertThrows(IllegalArgumentException.class,()->KeyMomentIndex.navigationOnly(MATCH,start,end,List.of(ranked)));assertTrue(index.edits().isEmpty());
    }
}
