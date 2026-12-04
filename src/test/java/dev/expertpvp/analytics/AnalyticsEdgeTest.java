package dev.expertpvp.analytics;

import dev.expertpvp.analytics.platform.CombatObservationHooks;
import dev.expertpvp.timeline.TimelineStamp;
import org.junit.jupiter.api.Test;
import java.util.*;
import static dev.expertpvp.analytics.AnalyticsModel.*;
import static org.junit.jupiter.api.Assertions.*;

/** Authored reducer edge tests. Independent STAT acceptance fixtures are maintained separately by QA. */
class AnalyticsEdgeTest {
    private static final UUID MATCH=new UUID(1,2),SELF=new UUID(3,4),OTHER=new UUID(5,6);
    private long seq=1;
    private TimelineStamp stamp(long time){return new TimelineStamp(time,++seq,time/50_000);}
    private AnalyticsCollector collector(){return new AnalyticsCollector(MATCH,SELF,new TimelineStamp(0,1,0),new AnalyticsConfig(MetricDefinitions.v1(),65536,true,CardDefinitions.defaults()));}
    private void event(AnalyticsCollector c,long time,Long round,Observation data){c.accept(new ObservedEvent(stamp(time),round,data,Quality.CONFIRMED,Provenance.SERVER_PROFILE,"fixture.explicit"));}
    private static double value(MatchSummary s,String key){return Objects.requireNonNull(s.metrics().get(key).value(),key);}
    @Test void pauseResumeIncludesKnownMissingTimeAndRejectsInactiveObservations(){
        var c=collector();c.resume(stamp(1_000_000),1L,0L);event(c,1_500_000,1L,new AttackAttempt(OTHER,.9,5.0,DistanceFormula.CENTER_3D,false));
        c.pause(stamp(2_000_000));event(c,2_500_000,1L,new Swing(Hand.MAIN));c.resume(stamp(3_000_000),1L,0L);event(c,3_500_000,1L,new Swing(Hand.OFF));
        TimelineStamp end=stamp(4_000_000);c.accept(new ObservedEvent(end,1L,new Boundary(BoundaryKind.ROUND_END,Outcome.UNKNOWN,"OBSERVED"),Quality.OBSERVED,Provenance.SERVER_PROFILE,"fixture.end"));
        var summary=c.finish(end,Outcome.UNKNOWN,"OBSERVED");assertTrue(summary.partial());assertEquals(.5,summary.rounds().getFirst().coverage());
        assertEquals(1,value(summary,"attack_attempts"));assertEquals(1,value(summary,"swing_observed"));assertEquals(2,value(summary,"active_duration_s"));assertNull(summary.metrics().get("accuracy_percent").value());
    }
    @Test void resumingInPreparationDoesNotReopenARoundThatEndedWhileDisabled(){
        var c=collector();c.resume(stamp(0),1L,0L);event(c,500_000,1L,new PhysicalClick(Button.LEFT,true));c.pause(stamp(1_000_000));
        c.resume(stamp(3_000_000),null,null);event(c,3_500_000,null,new PhysicalClick(Button.LEFT,true));var s=c.finish(stamp(4_000_000),Outcome.UNKNOWN,"OBSERVED");
        assertEquals(1,value(s,"active_duration_s"));assertEquals(1,value(s,"gameplay_clicks_left"));assertTrue(s.partial());
    }
    @Test void boundedOverflowStopsCollectorAndCannotClaimCompleteCoverage(){
        var cfg=new AnalyticsConfig(MetricDefinitions.v1(),64,true,CardDefinitions.defaults());
        var c=new AnalyticsCollector(MATCH,SELF,new TimelineStamp(0,1,0),cfg);c.resume(stamp(0),1L,0L);
        for(int i=1;i<=64;i++)event(c,i,1L,new PhysicalClick(Button.LEFT,true));
        assertTrue(c.diagnostics().overflowed());assertFalse(c.diagnostics().enabled());assertEquals(64,c.diagnostics().observations());
        var summary=c.finish(stamp(1_000_000),Outcome.UNKNOWN,"OBSERVED");assertTrue(summary.partial());assertEquals(63,value(summary,"gameplay_clicks_left"));assertNull(summary.metrics().get("accuracy_percent").value());
    }
    @Test void unknownActorCannotBecomeAnOwnHitFromTemporalCoincidence(){
        var c=collector();c.resume(stamp(0),1L,0L);TimelineStamp attack=stamp(100_000);c.accept(new ObservedEvent(attack,1L,new AttackAttempt(OTHER,1.0,3.0,DistanceFormula.CENTER_3D,true),Quality.OBSERVED,Provenance.CLIENT_OBSERVED,"fixture.attack"));
        event(c,110_000,1L,new HitEvidence(attack.eventSeq(),null,OTHER,HitOutcome.CONFIRMED,null,null));
        var s=c.finish(stamp(1_000_000),Outcome.UNKNOWN,"OBSERVED");assertEquals(0,value(s,"confirmed_hits"));assertEquals(1,value(s,"unknown_attempts"));assertNull(s.metrics().get("accuracy_percent").value());
    }
    @Test void contradictoryFinalOutcomesDegradeInsteadOfSelectingAConvenientHit(){
        var c=collector();c.resume(stamp(0),1L,0L);TimelineStamp attack=stamp(100_000);c.accept(new ObservedEvent(attack,1L,new AttackAttempt(OTHER,1.0,null,null,true),Quality.OBSERVED,Provenance.CLIENT_OBSERVED,"fixture.attack"));
        event(c,110_000,1L,new HitEvidence(attack.eventSeq(),SELF,OTHER,HitOutcome.CONFIRMED,null,null));event(c,120_000,1L,new HitEvidence(attack.eventSeq(),SELF,OTHER,HitOutcome.PROVEN_MISS,null,null));
        var s=c.finish(stamp(1_000_000),Outcome.UNKNOWN,"OBSERVED");assertNull(s.metrics().get("accuracy_percent").value());assertEquals(1,value(s,"unknown_attempts"));assertEquals(Quality.PARTIAL,s.metrics().get("confirmed_hits").quality());
    }
    @Test void invalidBoundaryDoesNotPoisonTheRetainedArchive(){
        var c=collector();c.resume(stamp(0),1L,0L);int before=c.diagnostics().observations();
        assertThrows(IllegalArgumentException.class,()->event(c,100_000,null,new Boundary(BoundaryKind.ROUND_START,Outcome.UNKNOWN,"OBSERVED")));
        assertEquals(before,c.diagnostics().observations());assertThrows(IllegalArgumentException.class,()->new SelfHealth(Double.NaN,20,0));
    }
    @Test void realRoundStartAfterResumeAddsOneMarkerWithoutReopeningObservedTime(){
        var c=collector();c.resume(stamp(0),1L,0L);
        TimelineStamp actualStart=stamp(100);c.accept(new ObservedEvent(actualStart,1L,new Boundary(BoundaryKind.ROUND_START,Outcome.UNKNOWN,"OBSERVED"),Quality.OBSERVED,Provenance.SERVER_PROFILE,"fixture.actual_round_start"));
        event(c,200,1L,new Boundary(BoundaryKind.ROUND_START,Outcome.UNKNOWN,"OBSERVED"));event(c,500_000,1L,new PhysicalClick(Button.LEFT,true));
        TimelineStamp end=stamp(1_000_000);c.accept(new ObservedEvent(end,1L,new Boundary(BoundaryKind.ROUND_END,Outcome.UNKNOWN,"OBSERVED"),Quality.OBSERVED,Provenance.SERVER_PROFILE,"fixture.end"));
        var summary=c.finish(end,Outcome.UNKNOWN,"OBSERVED");var marks=summary.moments().stream().filter(m->m.kind()==MomentKind.ROUND_START).toList();
        assertEquals(1,marks.size());assertEquals(actualStart,marks.getFirst().stamp());assertEquals(1,value(summary,"active_duration_s"));assertEquals(1,value(summary,"gameplay_clicks_left"));
    }
    @Test void manualEditsKeepPrimaryTelemetryAndPriorIndexesImmutable(){
        var c=collector();c.resume(stamp(0),1L,0L);event(c,500_000,1L,new SelfHealth(7,20,0));var s=c.finish(stamp(1_000_000),Outcome.UNKNOWN,"OBSERVED");
        List<ObservedEvent> original=s.archive().events();var base=new KeyMomentIndex(s);
        var added=base.addManual(stamp(1_100_000),600_000,null,1L,"Проверить момент");assertEquals(base.moments().size()+1,added.moments().size());
        UUID note=added.moments().stream().filter(m->m.kind()==MomentKind.MANUAL).findFirst().orElseThrow().eventId();var removed=added.removeManual(note,stamp(1_200_000));
        assertEquals(base.moments(),removed.moments());assertEquals(1,added.edits().size());assertEquals(2,removed.edits().size());assertSame(original,s.archive().events());
        assertThrows(UnsupportedOperationException.class,()->s.metrics().clear());assertThrows(UnsupportedOperationException.class,()->original.clear());
    }
    @Test void sharedOffRouterDoesNotDereferenceNativeArguments(){
        assertFalse(CombatObservationHooks.active());CombatObservationHooks.mouse(0,null,1);CombatObservationHooks.attackDispatch();CombatObservationHooks.swing(null,null);
        CombatObservationHooks.damage(null);CombatObservationHooks.critical(null);CombatObservationHooks.entityEvent(null);CombatObservationHooks.latency(null);CombatObservationHooks.teleport(7);CombatObservationHooks.ownTeleport();assertFalse(CombatObservationHooks.active());
    }
    @Test void collectorOwnerThreadAndArchiveVersionAreExplicit()throws Exception{
        var c=collector();Throwable[] failure=new Throwable[1];Thread t=new Thread(()->{try{c.archive();}catch(Throwable thrown){failure[0]=thrown;}});t.start();t.join();assertInstanceOf(IllegalStateException.class,failure[0]);
        c.resume(stamp(0),1L,0L);event(c,100_000,1L,new AttackAttempt(OTHER,.7,null,null,false));var old=c.finish(stamp(1_000_000),Outcome.UNKNOWN,"OBSERVED");
        var v2=new MetricDefinitions("fixture.metrics/2",.5,3_000_000,2_000_000,50,150,2);var regenerated=AnalyticsCollector.regenerate(old.archive(),v2);
        assertEquals(0,value(old,"cooldown_ready_attempts"));assertEquals(1,value(regenerated,"cooldown_ready_attempts"));assertEquals("expertpvp.metrics/1",old.metricVersion());assertEquals("fixture.metrics/2",regenerated.metricVersion());assertSame(old.archive(),regenerated.archive());
    }
}
