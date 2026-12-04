package dev.expertpvp.analytics;

import dev.expertpvp.timeline.TimelineStamp;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Immutable analytics domain. No Minecraft objects, replay wire DTOs, IO or rendering state. */
public final class AnalyticsModel {
    private AnalyticsModel() { }
    public enum Quality { UNKNOWN, PARTIAL, OBSERVED, PROBABLE, CONFIRMED }
    public enum Provenance { UNKNOWN, CLIENT_INPUT, CLIENT_OBSERVED, SERVER_OBSERVED, SERVER_PROFILE, MANUAL, DERIVED }
    public enum Button { LEFT, RIGHT }
    public enum Hand { MAIN, OFF }
    public enum DistanceFormula { CENTER_3D, CENTER_HORIZONTAL, EYE_TO_OBSERVED_AABB }
    public enum HitOutcome { CONFIRMED, PROBABLE, PROVEN_MISS }
    public enum Outcome { UNKNOWN, WIN, LOSS, DRAW }
    public enum BoundaryKind { MATCH_START, ROUND_START, ROUND_END, MATCH_END, CANCEL, DISCONNECT, LEVEL_CHANGE, UNKNOWN, CONFLICT }
    public enum MomentKind { ROUND_START, ROUND_END, MIN_SELF_HP, CONFIRMED_COMBO, PING_RISE, HIGH_PING_WINDOW, SELF_DAMAGE, SELF_DEATH, MATCH_END, MANUAL }

    public sealed interface Observation permits PhysicalClick,AttackAttempt,Swing,HitEvidence,SelfHealth,DamageObserved,
        CriticalObserved,PingSample,ParticipantPing,SelfLife,SpatialBoundary,Boundary,CoverageGap,CollectionState { }
    public record PhysicalClick(Button button,boolean gameplay) implements Observation {public PhysicalClick{Objects.requireNonNull(button);}}
    public record AttackAttempt(UUID target,Double ownCooldown,Double distance,DistanceFormula formula,boolean eligibleForConfirmedOutcome) implements Observation {
        public AttackAttempt{if(ownCooldown!=null){finite(ownCooldown);if(ownCooldown<0||ownCooldown>1)throw new IllegalArgumentException("Own cooldown range");}
            nonnegative(distance);if((distance==null)!=(formula==null))throw new IllegalArgumentException("Distance/formula presence");}
    }
    public record Swing(Hand hand) implements Observation {public Swing{Objects.requireNonNull(hand);}}
    public record HitEvidence(Long attemptEventSeq,UUID actor,UUID target,HitOutcome outcome,Double damage,Boolean critical) implements Observation {
        public HitEvidence{positiveNullable(attemptEventSeq);Objects.requireNonNull(outcome);nonnegative(damage);}
    }
    public record SelfHealth(double health,double maxHealth,double absorption) implements Observation {
        public SelfHealth{finite(health);finite(maxHealth);finite(absorption);if(health<0||maxHealth<=0||absorption<0)throw new IllegalArgumentException("Own health range");}
    }
    public record DamageObserved(UUID actor,UUID target,Double amount) implements Observation {public DamageObserved{nonnegative(amount);}}
    public record CriticalObserved(UUID actor,UUID target,boolean confirmed) implements Observation { }
    public record PingSample(int milliseconds) implements Observation {public PingSample{if(milliseconds<0)throw new IllegalArgumentException("Negative observed latency");}}
    public record ParticipantPing(UUID participant,String name,int milliseconds) implements Observation {
        public ParticipantPing {Objects.requireNonNull(participant);text(name,128);if(milliseconds<0)throw new IllegalArgumentException("Negative observed latency");}
    }
    public record SelfLife(boolean alive,boolean resurrection) implements Observation { }
    public record SpatialBoundary(UUID entity) implements Observation { }
    public record Boundary(BoundaryKind kind,Outcome outcome,String reason) implements Observation {
        public Boundary{Objects.requireNonNull(kind);Objects.requireNonNull(outcome);text(reason,256);}
    }
    public record CoverageGap(String reason) implements Observation {public CoverageGap{text(reason,256);}}
    public record CollectionState(boolean enabled,Long roundId,Long actualRoundStartUs) implements Observation {
        public CollectionState{positiveNullable(roundId);if((roundId==null)!=(actualRoundStartUs==null)||actualRoundStartUs!=null&&actualRoundStartUs<0)throw new IllegalArgumentException("Round collection context");}
    }
    public record RawObservation(Observation data,Quality quality,Provenance provenance,String sourceId) {
        public RawObservation{Objects.requireNonNull(data);Objects.requireNonNull(quality);Objects.requireNonNull(provenance);text(sourceId,256);}
        public ObservedEvent stamp(TimelineStamp stamp,Long roundId){return new ObservedEvent(stamp,roundId,data,quality,provenance,sourceId);}
    }
    public record ObservedEvent(TimelineStamp stamp,Long roundId,Observation data,Quality quality,Provenance provenance,String sourceId) {
        public ObservedEvent{Objects.requireNonNull(stamp);positiveNullable(roundId);Objects.requireNonNull(data);Objects.requireNonNull(quality);Objects.requireNonNull(provenance);text(sourceId,256);}
    }
    public record MetricResult(Double value,Double denominator,double coverage,Quality quality,Set<Provenance> provenance,
                               String metricVersion,String unit,String method) {
        public MetricResult{if(value!=null)finite(value);nonnegative(denominator);finite(coverage);if(coverage<0||coverage>1)throw new IllegalArgumentException("Metric coverage range");
            Objects.requireNonNull(quality);provenance=Set.copyOf(provenance);text(metricVersion,128);text(unit,64);text(method,1024);}
        public boolean available(){return value!=null;}
    }
    public record KeyMoment(UUID eventId,TimelineStamp stamp,Long roundId,MomentKind kind,Quality quality,Set<Provenance> provenance,
                            Long rangeEndUs,Long sourceEventSeq,Map<String,Double> numbers,String note) {
        public KeyMoment{Objects.requireNonNull(eventId);Objects.requireNonNull(stamp);positiveNullable(roundId);Objects.requireNonNull(kind);Objects.requireNonNull(quality);
            provenance=Set.copyOf(provenance);if(rangeEndUs!=null&&rangeEndUs<stamp.timeUs())throw new IllegalArgumentException("Moment range");positiveNullable(sourceEventSeq);
            numbers=Map.copyOf(numbers);numbers.values().forEach(AnalyticsModel::finite);text(note,4096);}
    }
    public record RoundSummary(long roundId,long startUs,long endUs,Outcome outcome,double coverage,Map<String,MetricResult> metrics) {
        public RoundSummary{if(roundId<1||startUs<0||endUs<startUs||coverage<0||coverage>1)throw new IllegalArgumentException("Round summary bounds");Objects.requireNonNull(outcome);metrics=Map.copyOf(metrics);}
    }
    public record Archive(UUID matchId,UUID selfId,TimelineStamp logicalStart,AnalyticsConfig config,List<ObservedEvent> events,
                          TimelineStamp finishedAt,Outcome outcome,String reason,TimelineStamp overflowAt) {
        public Archive{Objects.requireNonNull(matchId);Objects.requireNonNull(selfId);Objects.requireNonNull(logicalStart);Objects.requireNonNull(config);
            events=List.copyOf(events);Objects.requireNonNull(outcome);text(reason,256);if(events.size()>config.maxEvents())throw new IllegalArgumentException("Archive telemetry cap");}
    }
    /** Immutable review projection; raw archives remain independent and need not be loaded to display statistics. */
    public interface SummaryView {
        UUID matchId();UUID selfId();TimelineStamp start();TimelineStamp end();Outcome outcome();String reason();
        String metricVersion();Map<String,MetricResult> metrics();List<RoundSummary> rounds();List<KeyMoment> moments();boolean partial();
        default List<ParticipantLatency.Series> latency(){return List.of();}
        default MetricDefinitions latencyRules(){return MetricDefinitions.v2();}
    }
    public record MatchSummary(UUID matchId,UUID selfId,TimelineStamp start,TimelineStamp end,Outcome outcome,String reason,
                               String metricVersion,Map<String,MetricResult> metrics,List<RoundSummary> rounds,List<KeyMoment> moments,
                               Archive archive,boolean partial) implements SummaryView {
        public MatchSummary{Objects.requireNonNull(matchId);Objects.requireNonNull(selfId);Objects.requireNonNull(start);Objects.requireNonNull(end);Objects.requireNonNull(outcome);
            text(reason,256);text(metricVersion,128);metrics=Map.copyOf(metrics);rounds=List.copyOf(rounds);moments=List.copyOf(moments);Objects.requireNonNull(archive);}
        @Override public List<ParticipantLatency.Series> latency(){return ParticipantLatency.project(selfId,archive.events());}
        @Override public MetricDefinitions latencyRules(){return archive.config().definitions();}
    }
    static void finite(double number){if(!Double.isFinite(number))throw new IllegalArgumentException("Nonfinite analytics value");}
    private static void nonnegative(Double number){if(number!=null){finite(number);if(number<0)throw new IllegalArgumentException("Negative analytics value");}}
    private static void positiveNullable(Long value){if(value!=null&&value<1)throw new IllegalArgumentException("Nonpositive analytics identity");}
    static void text(String value,int maximum){Objects.requireNonNull(value);if(value.getBytes(StandardCharsets.UTF_8).length>maximum)throw new IllegalArgumentException("Analytics text limit");}
}
