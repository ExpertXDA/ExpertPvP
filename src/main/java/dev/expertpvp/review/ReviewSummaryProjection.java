package dev.expertpvp.review;

import dev.expertpvp.analytics.AnalyticsModel.*;
import dev.expertpvp.analytics.ParticipantLatency;
import dev.expertpvp.analytics.MetricDefinitions;
import dev.expertpvp.timeline.TimelineStamp;
import java.util.*;

/** Review-only immutable references. Holding it does not retain the collector's raw Archive. */
public record ReviewSummaryProjection(UUID matchId,UUID selfId,TimelineStamp start,TimelineStamp end,Outcome outcome,
                                      String reason,String metricVersion,Map<String,MetricResult> metrics,
                                      List<RoundSummary> rounds,List<KeyMoment> moments,boolean partial, List<ParticipantLatency.Series> latency, MetricDefinitions latencyRules) implements SummaryView {
    public ReviewSummaryProjection {metrics=Map.copyOf(metrics);rounds=List.copyOf(rounds);moments=List.copyOf(moments);latency=List.copyOf(latency);}
    public static ReviewSummaryProjection from(SummaryView summary){return new ReviewSummaryProjection(summary.matchId(),summary.selfId(),summary.start(),summary.end(),summary.outcome(),summary.reason(),summary.metricVersion(),summary.metrics(),summary.rounds(),summary.moments(),summary.partial(),summary.latency(),summary.latencyRules());}
    public static long referenceEnvelope(SummaryView summary){return Math.addExact(65536L + summary.latency().stream().mapToLong(series->series.points().size()*256L).sum(),Math.addExact(summary.metrics().size()*4096L,Math.addExact(summary.rounds().size()*1024L,summary.moments().size()*1024L)));}
}
