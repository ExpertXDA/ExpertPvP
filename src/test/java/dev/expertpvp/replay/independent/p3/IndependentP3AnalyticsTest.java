package dev.expertpvp.replay.independent.p3;

import dev.expertpvp.analytics.*;
import dev.expertpvp.timeline.TimelineStamp;
import org.junit.jupiter.api.Test;
import java.util.*;
import static dev.expertpvp.analytics.AnalyticsModel.*;
import static dev.expertpvp.replay.independent.p3.P3AnalyticsFixture.*;
import static org.junit.jupiter.api.Assertions.*;

/** Literal expected numbers from P3_METRIC_DEFINITIONS.md; no production writer-reader self-oracle. */
final class IndependentP3AnalyticsTest {
    private static void value(MatchSummary summary,String id,double expected){var actual=metric(summary,id).value();assertNotNull(actual,"Expected available literal metric "+id);assertEquals(expected,actual,1e-8,id);}
    private static void unavailable(MatchSummary summary,String id){assertNull(metric(summary,id).value(),id);}

    @Test void stat01_attemptsSwingsAndHitsHaveDifferentLiteralCounts(){
        var f=new P3AnalyticsFixture();f.event(100_000,new PhysicalClick(Button.LEFT,true));f.attack(200_000,false,.5,null);f.event(300_000,new Swing(Hand.MAIN));f.event(400_000,new Swing(Hand.OFF));var s=f.finish(1_000_000);
        value(s,"attack_attempts",1);value(s,"swing_observed",2);value(s,"confirmed_hits",0);value(s,"probable_hits",0);value(s,"proven_misses",0);value(s,"unknown_attempts",1);value(s,"click_to_swing_ratio",.5);
    }
    @Test void stat02_unconfirmedClientDispatchIsUnknownNeitherHitNorMiss(){
        var f=new P3AnalyticsFixture();f.attack(100_000,false,1d,null);var s=f.finish(1_000_000);value(s,"unknown_attempts",1);value(s,"confirmed_hits",0);value(s,"proven_misses",0);unavailable(s,"accuracy_percent");
    }
    @Test void stat03_completeFourAttemptOutcomeFixtureHasFiftyPercentAccuracy(){
        var f=new P3AnalyticsFixture();for(int n=1;n<=4;n++){long attack=f.attack(n*100_000L,true,1d,5d);f.hit(n*100_000L+10_000,attack,n%2==1?HitOutcome.CONFIRMED:HitOutcome.PROVEN_MISS);}var s=f.finish(1_000_000);
        value(s,"confirmed_attempts",2);value(s,"confirmed_hits",2);value(s,"proven_misses",2);value(s,"unknown_attempts",0);value(s,"accuracy_percent",50);assertEquals(4d,metric(s,"accuracy_percent").denominator());assertEquals(Quality.CONFIRMED,metric(s,"accuracy_percent").quality());
    }
    @Test void stat04_probableOnlyClassificationsAreExclusiveAndNeverBecomeConfirmedAccuracy(){
        var f=new P3AnalyticsFixture();long first=f.attack(100_000,true,1d,null);f.attack(200_000,true,1d,null);long third=f.attack(300_000,true,1d,null);f.attack(400_000,true,1d,null);f.hit(500_000,first,HitOutcome.PROBABLE);f.hit(600_000,third,HitOutcome.PROBABLE);var s=f.finish(1_000_000);
        value(s,"probable_hits",2);value(s,"confirmed_hits",0);value(s,"proven_misses",0);value(s,"unknown_attempts",2);unavailable(s,"accuracy_percent");assertFalse(metric(s,"probable_hits").method().isBlank());
    }
    @Test void stat05_noHitEvidenceShowsNaRatherThanZeroOrPerfectAccuracy(){
        var f=new P3AnalyticsFixture();for(int n=1;n<=3;n++)f.attack(n*100_000L,false,null,null);var s=f.finish(1_000_000);unavailable(s,"accuracy_percent");value(s,"unknown_attempts",3);value(s,"proven_misses",0);
    }
    @Test void stat06_cpsExactOneSecondWindowEdgesAndRoundEndAreIndependentLiteralValues(){
        var f=new P3AnalyticsFixture();long[] times={0,100_000,200_000,999_999,1_000_000,1_200_000,1_500_000,1_900_000,2_000_000};boolean[] left={true,true,false,true,true,false,true,false,true};
        for(int n=0;n<times.length;n++)f.event(times[n],new PhysicalClick(left[n]?Button.LEFT:Button.RIGHT,true));var s=f.finish(2_000_000);
        value(s,"cps_left_mean",2.5);value(s,"cps_right_mean",1.5);value(s,"cps_left_peak",3);value(s,"cps_right_peak",2);
    }
    @Test void stat07_guiClicksDoNotContributeToCombatCpsOrAttempts(){
        var f=new P3AnalyticsFixture();f.event(100_000,new PhysicalClick(Button.LEFT,false));f.event(200_000,new PhysicalClick(Button.RIGHT,false));var s=f.finish(1_000_000);value(s,"attack_attempts",0);value(s,"cps_left_mean",0);value(s,"cps_right_mean",0);
    }
    @Test void stat08_readyThresholdIsPointNineAndUnknownCooldownIsSeparate(){
        var f=new P3AnalyticsFixture();Double[] values={.2,.75,.9,1d,null};for(int n=0;n<values.length;n++)f.attack((n+1)*100_000L,false,values[n],null);var s=f.finish(1_000_000);
        value(s,"cooldown_ready_attempts",2);value(s,"cooldown_unready_attempts",2);value(s,"cooldown_unknown_attempts",1);value(s,"cooldown_ready_ratio",.5);assertEquals(4d,metric(s,"cooldown_ready_ratio").denominator());
    }
    @Test void stat09_threeFourFiveCenterDistanceIsNotPooledWithHorizontalFormula(){
        var f=new P3AnalyticsFixture();f.attack(100_000,false,1d,5d);f.event(200_000,new AttackAttempt(OTHER,1d,3d,DistanceFormula.CENTER_HORIZONTAL,false));f.attack(300_000,false,1d,null);var s=f.finish(1_000_000);
        value(s,"observed_distance_mean",5);value(s,"observed_distance_max",5);assertTrue(metric(s,"observed_distance_mean").method().contains("CENTER_3D"));
    }
    @Test void stat10_spatialDiscontinuityDoesNotInventDistanceOrInterAttemptInterval(){
        var f=new P3AnalyticsFixture();f.attack(100_000,false,1d,5d);f.event(200_000,new SpatialBoundary(SELF));f.attack(300_000,false,1d,null);var s=f.finish(1_000_000);value(s,"observed_distance_mean",5);unavailable(s,"attempt_interval_mean_us");
    }
    @Test void stat11_roundBoundaryBreaksConfirmedComboAndPeakReferencesActualThirdHit(){
        var f=new P3AnalyticsFixture();long peak=0;for(int n=1;n<=3;n++){long a=f.attack(n*100_000L,true,1d,null);peak=f.hit(n*100_000L+10_000,a,HitOutcome.CONFIRMED);}f.endRound(500_000,Outcome.WIN);f.beginRound(700_000,2);for(int n=8;n<=9;n++){long a=f.attack(n*100_000L,true,1d,null);f.hit(n*100_000L+10_000,a,HitOutcome.CONFIRMED);}var s=f.finish(1_000_000);value(s,"confirmed_combo_max",3);final long expected=peak;assertTrue(s.moments().stream().anyMatch(moment->moment.kind()==MomentKind.CONFIRMED_COMBO&&Objects.equals(moment.sourceEventSeq(),expected)));
    }
    @Test void stat12_uncorrelatedOrProbableHitsCannotProduceConfirmedCombo(){
        var f=new P3AnalyticsFixture();for(int n=1;n<=3;n++)f.event(n*100_000L,new HitEvidence(null,SELF,OTHER,HitOutcome.CONFIRMED,null,null),Quality.CONFIRMED,Provenance.SERVER_OBSERVED);long a=f.attack(400_000,true,1d,null);f.hit(500_000,a,HitOutcome.PROBABLE);var s=f.finish(1_000_000);value(s,"confirmed_hits",3);value(s,"probable_hits",1);unavailable(s,"confirmed_combo_max");unavailable(s,"accuracy_percent");assertTrue(s.moments().stream().noneMatch(moment->moment.kind()==MomentKind.CONFIRMED_COMBO));
    }
    @Test void stat13_hpMinAndAbsorptionDeltaUseOnlyObservedOwnSamples(){
        var f=new P3AnalyticsFixture();f.event(100_000,new SelfHealth(20,20,4));long minimum=f.event(200_000,new SelfHealth(7,20,0));f.event(300_000,new SelfHealth(13,20,2));var s=f.finish(1_000_000);value(s,"self_hp_min",7);value(s,"self_hp_max",20);value(s,"absorption_delta",-2);var moment=s.moments().stream().filter(m->m.kind()==MomentKind.MIN_SELF_HP).findFirst().orElseThrow();assertEquals(minimum,moment.sourceEventSeq());assertEquals(200_000,moment.stamp().timeUs());
    }
    @Test void stat14_missingAttackerAndAmountRemainNullNotGuessedFromHpDelta(){
        var f=new P3AnalyticsFixture();f.event(100_000,new SelfHealth(20,20,0));f.event(200_000,new SelfHealth(7,20,0));f.event(300_000,new DamageObserved(null,SELF,null));var s=f.finish(1_000_000);value(s,"received_damage_observations",1);unavailable(s,"received_damage_amount");var raw=s.archive().events().stream().map(ObservedEvent::data).filter(DamageObserved.class::isInstance).map(DamageObserved.class::cast).findFirst().orElseThrow();assertNull(raw.actor());assertNull(raw.amount());value(s,"confirmed_hits",0);
    }
    @Test void stat15_pingLiteralMedianMeanMaxAndAdjacentJitterDoNotExplainDefeat(){
        var f=new P3AnalyticsFixture();long[] times={0,500_000,1_000_000,3_000_000,6_000_000};int[] rtt={20,40,100,60,200};for(int n=0;n<times.length;n++)f.event(times[n],new PingSample(rtt[n]));var s=f.finish(7_000_000);value(s,"ping_mean",84);value(s,"ping_median",60);value(s,"ping_max",200);value(s,"ping_jitter",40);assertTrue(s.moments().stream().noneMatch(moment->moment.note().matches("(?is).*(?:причина поражения|caused.{0,20}loss|because.{0,20}lost).*")));
    }
    @Test void stat16_missingPingIsNaAndCannotBecomeFreshRepeatedZeroSamples(){
        var f=new P3AnalyticsFixture();var s=f.finish(1_000_000);for(String id:List.of("ping_mean","ping_median","ping_max","ping_jitter")){unavailable(s,id);assertEquals(0,metric(s,id).coverage());}
    }
    @Test void stat17_matchAggregationCountsRawEventsOnceAndKeepsRoundIsolation(){
        var f=new P3AnalyticsFixture();f.attack(100_000,false,1d,null);f.attack(200_000,false,1d,null);f.endRound(500_000,Outcome.WIN);f.beginRound(700_000,2);f.attack(800_000,false,1d,null);var s=f.finish(1_000_000);value(s,"attack_attempts",3);assertEquals(2,s.rounds().size());assertEquals(2d,s.rounds().get(0).metrics().get("attack_attempts").value());assertEquals(1d,s.rounds().get(1).metrics().get("attack_attempts").value());
    }
    @Test void stat18_regenerationChangesExplicitFormulaVersionNotArchivedPrimaryData(){
        var f=new P3AnalyticsFixture();f.attack(100_000,false,.6,null);f.attack(200_000,false,.95,null);var old=f.finish(1_000_000);var raw=List.copyOf(old.archive().events());var v2=new MetricDefinitions("expertpvp.metrics/2",.5,3_000_000,2_000_000,50,150,2);var newer=AnalyticsCollector.regenerate(old.archive(),v2);
        assertEquals("expertpvp.metrics/1",old.metricVersion());assertEquals("expertpvp.metrics/2",newer.metricVersion());value(old,"cooldown_ready_ratio",.5);value(newer,"cooldown_ready_ratio",1);assertEquals(raw,newer.archive().events());assertEquals(raw,old.archive().events());
    }

    @Test void toggle06_08_pauseKeepsPartialCoverageAndCannotJoinCombosOrIntervalsAcrossDisabledWindow(){
        var f=new P3AnalyticsFixture();for(int n=1;n<=2;n++){long attempt=f.attack(n*100_000L,true,1d,null);f.hit(n*100_000L+10_000,attempt,HitOutcome.CONFIRMED);}f.collector.pause(f.stamp(500_000));int before=f.collector.diagnostics().observations();
        f.attack(600_000,true,1d,null);assertEquals(before,f.collector.diagnostics().observations());f.collector.resume(f.stamp(750_000),1L,0L);for(int n=8;n<=9;n++){long attempt=f.attack(n*100_000L,true,1d,null);f.hit(n*100_000L+10_000,attempt,HitOutcome.CONFIRMED);}var s=f.finish(1_000_000);
        value(s,"attack_attempts",4);value(s,"confirmed_combo_max",2);assertEquals(Quality.PARTIAL,metric(s,"confirmed_combo_max").quality());unavailable(s,"accuracy_percent");value(s,"attempt_interval_mean_us",100_000);assertTrue(s.partial());assertEquals(1,s.rounds().size());assertEquals(.75,s.rounds().getFirst().coverage(),1e-9);
    }

    @Test void toggle08_lateCollectorStartUsesActualRoundStartAndCannotClaimFullMatchOrAccuracy(){
        var collector=new AnalyticsCollector(MATCH,SELF,new TimelineStamp(0,1,0),AnalyticsConfig.defaults());collector.resume(new TimelineStamp(1_000_000,2,20),1L,0L);
        collector.accept(new ObservedEvent(new TimelineStamp(1_200_000,3,24),1L,new AttackAttempt(OTHER,1d,null,null,true),Quality.OBSERVED,Provenance.CLIENT_OBSERVED,"literal"));
        collector.accept(new ObservedEvent(new TimelineStamp(1_300_000,4,26),1L,new HitEvidence(3L,SELF,OTHER,HitOutcome.CONFIRMED,null,null),Quality.CONFIRMED,Provenance.SERVER_PROFILE,"literal"));
        collector.accept(new ObservedEvent(new TimelineStamp(2_000_000,5,40),1L,new Boundary(BoundaryKind.ROUND_END,Outcome.UNKNOWN,"literal"),Quality.OBSERVED,Provenance.SERVER_PROFILE,"literal"));
        var s=collector.finish(new TimelineStamp(2_000_000,6,40),Outcome.UNKNOWN,"literal late finish");assertTrue(s.partial());assertEquals(0,s.rounds().getFirst().startUs());assertEquals(.5,s.rounds().getFirst().coverage(),1e-9);value(s,"attack_attempts",1);unavailable(s,"accuracy_percent");
    }
}
