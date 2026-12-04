package dev.expertpvp.awareness;

import dev.expertpvp.analytics.MetricDefinitions;
import dev.expertpvp.analytics.ParticipantLatency;
import dev.expertpvp.timeline.TimelineStamp;
import org.junit.jupiter.api.Test;
import java.util.*;
import static dev.expertpvp.analytics.AnalyticsModel.*;
import static org.junit.jupiter.api.Assertions.*;

final class CombatAwarenessTest {
    @Test void latencyGapsDoNotCountAsAConnectionSpikeOrEvidenceOfStability() {
        var self=UUID.randomUUID();
        var opponent=UUID.randomUUID();
        var builder=new ParticipantLatency.Builder(self);
        builder.accept(sample(0,1,new PingSample(25)));
        builder.accept(sample(10_000,2,new ParticipantPing(opponent,"Opponent",40)));
        builder.accept(sample(500_000,3,new ParticipantPing(opponent,"Opponent",170)));
        builder.accept(sample(900_000,4,new CoverageGap("teleport")));
        builder.accept(sample(20_000_000,5,new ParticipantPing(opponent,"Opponent",750)));
        var series=builder.finish();
        assertEquals(2,series.size());
        var metrics=ParticipantLatency.metrics(series.getLast().points(),22_000_000,MetricDefinitions.v2());
        assertEquals(3,metrics.samples());
        assertEquals(1,metrics.spikes());
        assertEquals(130,metrics.largestSpike());
        assertEquals(750,metrics.p95());
        assertNull(metrics.highFraction());
        assertTrue(metrics.coverage()<.03);
        assertNull(ParticipantLatency.metrics(series.getFirst().points(),22_000_000,MetricDefinitions.v2()).jitter());
    }

    @Test void invalidOrDuplicatedStopsAreRepairedWithoutTouchingFeatureToggles() {
        var settings=new AwarenessSettings();
        settings.tab.stops=new int[]{99999,30,-7,30};
        settings.tab.enabled=false;
        settings.validate();
        assertArrayEquals(new int[]{9996,9997,9998,9999},settings.tab.stops);
        assertFalse(settings.tab.enabled);
        settings.tab=new AwarenessSettings.Tab();
        assertEquals(0xff68deff,settings.tab.color(0));
        assertEquals(0xff99b7ff,settings.tab.color(100));
        assertEquals(0xffff6cb9,settings.tab.color(4000));
        assertEquals(0xffe1e6f0,settings.tab.color(-1));
    }

    @Test void roundFilterKeepsExactRoundEndAndBoundsLegacySamples() {
        var before=point(99,1L,0,Quality.OBSERVED);
        var legacyInside=point(100,null,0,Quality.OBSERVED);
        var otherRound=point(150,2L,0,Quality.OBSERVED);
        var markedEnd=point(200,1L,0,Quality.OBSERVED);
        var legacyEnd=point(200,null,0,Quality.OBSERVED);
        var input=new ParticipantLatency.Series(UUID.randomUUID(),"Rival",List.of(before,legacyInside,otherRound,markedEnd,legacyEnd));
        var round=new RoundSummary(1,100,200,Outcome.UNKNOWN,1,Map.of());
        assertEquals(List.of(legacyInside,markedEnd),ParticipantLatency.forRound(input,round).points());
        assertSame(input,ParticipantLatency.forRound(input,null));
    }

    @Test void hoverFindsAnObservedSampleOnlyWithinTheAnchoredCoverage() {
        var anchor=point(200,2L,1,Quality.OBSERVED);
        var nearestCompatible=point(160,2L,1,Quality.OBSERVED);
        var nearbyUnknown=point(195,2L,1,Quality.UNKNOWN);
        var previousRound=point(198,1L,1,Quality.OBSERVED);
        var nextSegment=point(199,2L,2,Quality.OBSERVED);
        var series=new ParticipantLatency.Series(UUID.randomUUID(),"Rival",List.of(nearestCompatible,nearbyUnknown,previousRound,nextSegment));
        assertSame(nextSegment,ParticipantLatency.nearestSample(series,200,null));
        assertSame(nearestCompatible,ParticipantLatency.nearestSample(series,200,anchor));
        assertNull(ParticipantLatency.nearestSample(series,200,point(200,3L,1,Quality.OBSERVED)));
    }

    private static ParticipantLatency.Point point(long time,Long round,int segment,Quality quality){
        return new ParticipantLatency.Point(new TimelineStamp(time,1,1),round,segment,70,quality,Provenance.SERVER_OBSERVED);
    }

    private static ObservedEvent sample(long time,long seq,Observation observation) {
        return new ObservedEvent(new TimelineStamp(time,seq,seq),1L,observation,Quality.OBSERVED,Provenance.SERVER_OBSERVED,"test");
    }
}
