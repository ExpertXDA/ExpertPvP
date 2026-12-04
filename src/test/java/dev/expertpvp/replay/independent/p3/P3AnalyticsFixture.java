package dev.expertpvp.replay.independent.p3;

import dev.expertpvp.analytics.*;
import dev.expertpvp.timeline.TimelineStamp;
import java.util.*;
import static dev.expertpvp.analytics.AnalyticsModel.*;

/** Literal shared-clock fixture; never reads the production reducer or uses recorder output as truth. */
final class P3AnalyticsFixture {
    static final UUID MATCH=UUID.fromString("11111111-1111-1111-1111-111111111111");
    static final UUID SELF=P3LifecycleFixture.SELF,OTHER=P3LifecycleFixture.OTHER;
    final AnalyticsCollector collector=new AnalyticsCollector(MATCH,SELF,new TimelineStamp(0,1,0),new AnalyticsConfig(MetricDefinitions.v1(),65536,true,CardDefinitions.defaults()));
    long sequence=1;Long round=1L;
    P3AnalyticsFixture(){collector.resume(stamp(0),null,null);event(0,new Boundary(BoundaryKind.MATCH_START,Outcome.UNKNOWN,"literal start"));event(0,new Boundary(BoundaryKind.ROUND_START,Outcome.UNKNOWN,"literal round1"));}
    TimelineStamp stamp(long us){return new TimelineStamp(us,++sequence,us/50_000);}
    long event(long us,Observation data){return event(us,data,Quality.OBSERVED,Provenance.CLIENT_OBSERVED);}
    long event(long us,Observation data,Quality quality,Provenance provenance){var stamp=stamp(us);collector.accept(new ObservedEvent(stamp,round,data,quality,provenance,"independent.literal"));return stamp.eventSeq();}
    long attack(long us,boolean eligible,Double cooldown,Double distance){return event(us,new AttackAttempt(OTHER,cooldown,distance,distance==null?null:DistanceFormula.CENTER_3D,eligible));}
    long hit(long us,long attempt,HitOutcome outcome){return event(us,new HitEvidence(attempt,SELF,OTHER,outcome,null,null),outcome==HitOutcome.PROBABLE?Quality.PROBABLE:Quality.CONFIRMED,Provenance.SERVER_PROFILE);}
    void endRound(long us,Outcome result){event(us,new Boundary(BoundaryKind.ROUND_END,result,"literal endround"));round=null;}
    void beginRound(long us,long id){round=id;event(us,new Boundary(BoundaryKind.ROUND_START,Outcome.UNKNOWN,"literal newround"));}
    MatchSummary finish(long us){if(round!=null)endRound(us,Outcome.UNKNOWN);return collector.finish(stamp(us),Outcome.UNKNOWN,"literal finish");}
    static MetricResult metric(MatchSummary summary,String id){var result=summary.metrics().get(id);if(result==null)throw new AssertionError("Missing frozen metric ID "+id);return result;}
}
