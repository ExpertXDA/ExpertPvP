package dev.expertpvp.analytics;
import dev.expertpvp.timeline.TimelineStamp;
import org.junit.jupiter.api.Test;
import java.util.*;
import static dev.expertpvp.analytics.AnalyticsModel.*;
import static org.junit.jupiter.api.Assertions.*;

final class PracticalEstimatesTest {
 private final UUID self=UUID.randomUUID(),target=UUID.randomUUID();private long sequence=1;
 private TimelineStamp stamp(long us){return new TimelineStamp(us,++sequence,us/50_000);}
 private AnalyticsCollector collector(){var c=new AnalyticsCollector(UUID.randomUUID(),self,new TimelineStamp(0,1,0),AnalyticsConfig.defaults());c.resume(stamp(0),1L,0L);return c;}
 private void add(AnalyticsCollector c,long us,Observation event){c.accept(new ObservedEvent(stamp(us),1L,event,Quality.CONFIRMED,Provenance.SERVER_OBSERVED,"test"));}
 private void attack(AnalyticsCollector c,long us,UUID who){add(c,us,new AttackAttempt(who,1d,3d,DistanceFormula.CENTER_3D,false));}
 private MatchSummary end(AnalyticsCollector c){return c.finish(stamp(10_000_000),Outcome.WIN,"OBSERVED");}
 @Test void knownServerDamageProducesExplicitEstimateWithoutChangingStrictAccuracy(){var c=collector();attack(c,100_000,target);add(c,200_000,new DamageObserved(self,target,null));attack(c,500_000,target);add(c,600_000,new DamageObserved(self,target,null));attack(c,900_000,target);var s=end(c);assertNull(s.metrics().get("accuracy_percent").value());assertEquals(2,s.metrics().get("estimated_hits").value());assertEquals(200d/3,s.metrics().get("estimated_accuracy_percent").value(),.0001);assertEquals(Quality.PROBABLE,s.metrics().get("estimated_accuracy_percent").quality());assertEquals(2,s.metrics().get("estimated_combo_max").value());assertEquals(1,s.metrics().get("estimated_unmatched_attempts").value());}
 @Test void wrongActorTargetAndOldFeedbackCannotCreateMatches(){var c=collector();attack(c,100_000,target);add(c,200_000,new DamageObserved(null,target,null));add(c,300_000,new DamageObserved(UUID.randomUUID(),target,null));add(c,400_000,new DamageObserved(self,UUID.randomUUID(),null));add(c,2_000_000,new DamageObserved(self,target,null));var s=end(c);assertEquals(0,s.metrics().get("estimated_hits").value());assertEquals(0,s.metrics().get("estimated_accuracy_percent").value());}
 @Test void oneFeedbackMatchesAtMostOneAttemptAndUnknownSwingsDoNotProveMisses(){var c=collector();attack(c,100_000,target);attack(c,150_000,target);add(c,200_000,new DamageObserved(self,target,null));attack(c,300_000,null);attack(c,400_000,target);add(c,450_000,new DamageObserved(self,target,null));var s=end(c);assertEquals(2,s.metrics().get("estimated_hits").value());assertEquals(2,s.metrics().get("estimated_combo_max").value());}
 @Test void ownHealthLossEstimateDoesNotCountHealingOrCrossSpatialGap(){var c=collector();add(c,100_000,new SelfHealth(20,20,4));add(c,200_000,new SelfHealth(18,20,2));add(c,300_000,new SelfHealth(20,20,2));add(c,400_000,new CoverageGap("missing data"));add(c,500_000,new SelfHealth(5,20,0));var s=end(c);assertEquals(4,s.metrics().get("estimated_received_damage").value());assertNull(s.metrics().get("received_damage_amount").value());}
 @Test void noAttemptsIsUnknownAccuracyRatherThanFakePerfectScore(){var s=end(collector());assertNull(s.metrics().get("estimated_accuracy_percent").value());assertEquals(0,s.metrics().get("estimated_hits").value());}
 @Test void routinePositionUpdatesDoNotEraseDamageOrHealthEvidence(){var c=collector();add(c,100_000,new SelfHealth(20,20,0));attack(c,200_000,target);add(c,250_000,new SpatialBoundary(target));add(c,300_000,new DamageObserved(self,target,null));add(c,400_000,new SelfHealth(16,20,0));var s=end(c);assertEquals(1,s.metrics().get("estimated_hits").value());assertEquals(100,s.metrics().get("estimated_accuracy_percent").value());assertEquals(4,s.metrics().get("estimated_received_damage").value());}
 @Test void partialEstimateKeepsVisibleApproximationLabel(){var metric=new MetricResult(52.9,85d,.8,Quality.PARTIAL,Set.of(Provenance.DERIVED),"expertpvp.metrics/2","%","Оценка: связь с серверным уроном");assertTrue(dev.expertpvp.review.ReviewText.value(metric).startsWith("≈"));assertTrue(dev.expertpvp.review.ReviewText.metricQuality(metric).equals(dev.expertpvp.i18n.UiText.tr("expertpvp.ui.estimate_may_be_inaccurate_9f89452a")));}
}
