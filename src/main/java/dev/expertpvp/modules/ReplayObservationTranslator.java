package dev.expertpvp.modules;

import com.google.gson.JsonObject;
import dev.expertpvp.analytics.AnalyticsModel;
import dev.expertpvp.duel.lifecycle.LifecycleEvent;
import dev.expertpvp.replay.model.EprjModel;
import dev.expertpvp.replay.model.EprjModel.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Function;

/** Composition boundary only: analytics itself never imports replay DTOs or storage. */
public final class ReplayObservationTranslator {
    public static final String INPUT_ADAPTER=EprjModel.COMBAT_OBSERVATION_ADAPTER;
    private ReplayObservationTranslator(){}
    public static Stamp stamp(dev.expertpvp.timeline.TimelineStamp stamp){return new Stamp(stamp.timeUs(),stamp.eventSeq(),stamp.clientTickSeq());}
    public static MatchRoundEvent boundary(LifecycleEvent event,Long epoch){
        MatchSignal signal=MatchSignal.valueOf(event.kind().name());
        SignalSource source=switch(event.evidence().source()){
            case SYSTEM->SignalSource.SYSTEM;case TITLE->SignalSource.TITLE;case SUBTITLE->SignalSource.SUBTITLE;
            case ACTIONBAR->SignalSource.ACTIONBAR;case SCOREBOARD->SignalSource.SCOREBOARD;case MANUAL->SignalSource.MANUAL;default->SignalSource.UNKNOWN;
        };
        var profile=event.profile();List<Participant> participants=event.participants().stream().map(p->new Participant(p.uuid(),null,p.displayName())).toList();
        return new MatchRoundEvent(signal,event.matchId(),event.roundId(),epoch,profile==null?"manual":profile.id(),profile==null?1:profile.version(),event.evidence().ruleId(),source,event.evidence().confidence(),participants,
            EprjModel.Outcome.valueOf(event.outcome().name()),reason(event.reason()));
    }
    public static Reason reason(LifecycleEvent.EndReason reason){return switch(reason){
        case CANCELLED->Reason.CANCELLED;case INTERRUPTED->Reason.DISCONNECT;case SUPERSEDED->Reason.SUPERSEDED;
        case END_UNOBSERVED->Reason.END_UNOBSERVED;case LEVEL_CHANGE->Reason.WORLD_CHANGE;case MANUAL->Reason.MANUAL;
        default->Reason.UNSPECIFIED;
    };}
    public static Optional<Event> observation(AnalyticsModel.ObservedEvent observed,UUID self,Function<UUID,TrackRef> tracks,long epoch){
        var data=observed.data();TrackRef own=tracks.apply(self),actor=own,target=null;
        CombatType type=null;Float damage=null,health=null,maxHealth=null,absorption=null,cooldown=null;Double distance=null;DistanceFormula formula=null;Hand hand=null;
        if(data instanceof AnalyticsModel.AttackAttempt attempt){
            type=CombatType.ATTACK_ATTEMPT;target=attempt.target()==null?null:tracks.apply(attempt.target());cooldown=f32(attempt.ownCooldown());distance=attempt.distance();
            formula=attempt.formula()==null?null:DistanceFormula.valueOf(attempt.formula().name());hand=Hand.MAIN;
        }else if(data instanceof AnalyticsModel.Swing swing){type=CombatType.SWING_OBSERVED;hand=swing.hand()==AnalyticsModel.Hand.MAIN?Hand.MAIN:Hand.OFF;}
        else if(data instanceof AnalyticsModel.SelfHealth ownHealth){type=CombatType.SELF_HEALTH;health=f32(ownHealth.health());maxHealth=f32(ownHealth.maxHealth());absorption=f32(ownHealth.absorption());}
        else if(data instanceof AnalyticsModel.DamageObserved received){
            type=CombatType.DAMAGE_EVENT_OBSERVED;actor=received.actor()==null?null:tracks.apply(received.actor());target=received.target()==null?null:tracks.apply(received.target());damage=f32(received.amount());
        }else if(data instanceof AnalyticsModel.SelfLife life&&life.resurrection())type=CombatType.TOTEM_OBSERVED;
        else if(data instanceof AnalyticsModel.SelfLife life&&!life.alive())type=CombatType.DEATH_OBSERVED;
        else if(data instanceof AnalyticsModel.PhysicalClick click&&!click.gameplay())return Optional.empty();
        if(type!=null)return Optional.of(new CombatEvent(type,actor,target,damage,health,maxHealth,absorption,cooldown,distance,formula,hand,
            provenance(observed.provenance()),quality(observed.quality()),observed.stamp().eventSeq()));
        JsonObject value=new JsonObject();value.addProperty("schema",1);value.addProperty("sourceId",observed.sourceId());value.addProperty("quality",observed.quality().name());value.addProperty("provenance",observed.provenance().name());
        if(data instanceof AnalyticsModel.PhysicalClick click){value.addProperty("kind","PHYSICAL_CLICK");value.addProperty("button",click.button().name());value.addProperty("gameplay",click.gameplay());}
        else if(data instanceof AnalyticsModel.ParticipantPing ping){value.addProperty("kind","PARTICIPANT_PING");uuid(value,"participant",ping.participant());value.addProperty("milliseconds",ping.milliseconds());}
        else if(data instanceof AnalyticsModel.PingSample ping){value.addProperty("kind","PING_SAMPLE");value.addProperty("milliseconds",ping.milliseconds());}
        else if(data instanceof AnalyticsModel.HitEvidence hit){
            value.addProperty("kind","HIT_EVIDENCE");value.addProperty("attemptEventSeq",hit.attemptEventSeq());uuid(value,"actor",hit.actor());uuid(value,"target",hit.target());
            value.addProperty("outcome",hit.outcome().name());value.addProperty("damage",hit.damage());value.addProperty("critical",hit.critical());
        }else if(data instanceof AnalyticsModel.CriticalObserved critical){value.addProperty("kind","CRITICAL_OBSERVED");uuid(value,"actor",critical.actor());uuid(value,"target",critical.target());value.addProperty("confirmed",critical.confirmed());}
        else if(data instanceof AnalyticsModel.SpatialBoundary spatial){value.addProperty("kind","SPATIAL_BOUNDARY");uuid(value,"entity",spatial.entity());}
        else if(data instanceof AnalyticsModel.SelfLife life){value.addProperty("kind","SELF_LIFE");value.addProperty("alive",life.alive());value.addProperty("resurrection",life.resurrection());}
        else if(data instanceof AnalyticsModel.CoverageGap gap){value.addProperty("kind","ANALYTICS_COVERAGE_GAP");value.addProperty("reason",gap.reason());}
        else if(data instanceof AnalyticsModel.CollectionState state){value.addProperty("kind","ANALYTICS_COLLECTION_STATE");value.addProperty("enabled",state.enabled());value.addProperty("roundId",state.roundId());value.addProperty("actualRoundStartUs",state.actualRoundStartUs());}
        else if(data instanceof AnalyticsModel.Boundary boundary){value.addProperty("kind","ANALYTICS_BOUNDARY");value.addProperty("boundary",boundary.kind().name());value.addProperty("outcome",boundary.outcome().name());value.addProperty("reason",boundary.reason());}
        else throw new IllegalArgumentException("Unsupported immutable observation type");
        byte[] bytes=value.toString().getBytes(StandardCharsets.UTF_8);if(bytes.length>16384)throw new IllegalArgumentException("Observation attachment cap");
        return Optional.of(new VisualEvent(VisualScope.EPOCH,null,null,epoch,new VisualAttachment(INPUT_ADAPTER,1,new OpaqueVisual(new Bytes(bytes)))));
    }
    private static void uuid(JsonObject object,String key,UUID value){object.addProperty(key,value==null?null:value.toString());}
    private static Float f32(Double value){if(value==null)return null;float converted=value.floatValue();if(!Float.isFinite(converted)||value!=0d&&converted==0f)throw new IllegalArgumentException("Observed scalar cannot be represented as EPRJ f32");return converted;}
    private static Quality quality(AnalyticsModel.Quality value){return switch(value){case UNKNOWN->Quality.UNKNOWN;case PARTIAL->Quality.PARTIAL;case OBSERVED->Quality.OBSERVED;case PROBABLE->Quality.ESTIMATED;case CONFIRMED->Quality.CONFIRMED;};}
    private static Provenance provenance(AnalyticsModel.Provenance value){return switch(value){case UNKNOWN->Provenance.UNKNOWN;case CLIENT_INPUT->Provenance.CLIENT_STATE;case CLIENT_OBSERVED->Provenance.CLIENT_OBSERVED;case SERVER_OBSERVED,SERVER_PROFILE->Provenance.SERVER_EVENT;case MANUAL->Provenance.USER_MARKER;case DERIVED->Provenance.DERIVED;};}
}
