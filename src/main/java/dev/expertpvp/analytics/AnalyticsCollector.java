package dev.expertpvp.analytics;

import dev.expertpvp.timeline.TimelineStamp;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static dev.expertpvp.analytics.AnalyticsModel.*;

/** Client-owned bounded telemetry; expensive/sorted calculations happen only on explicit summary generation. */
public final class AnalyticsCollector {
    public record Diagnostics(boolean enabled,boolean closed,int observations,int maximum,boolean overflowed,long estimatedManagedBytes) { }
    private final Thread owner=Thread.currentThread();
    private final UUID matchId,selfId;
    private final TimelineStamp start;
    private final AnalyticsConfig config;
    private final List<ObservedEvent> events=new ArrayList<>();
    private TimelineStamp last,finished,overflow;
    private Long currentRound,currentRoundStart;
    private boolean enabled,closed;
    private Outcome outcome=Outcome.UNKNOWN;
    private String reason="";
    public AnalyticsCollector(UUID matchId,UUID selfId,TimelineStamp logicalMatchStart,AnalyticsConfig config){
        this.matchId=Objects.requireNonNull(matchId);this.selfId=Objects.requireNonNull(selfId);start=Objects.requireNonNull(logicalMatchStart);this.config=Objects.requireNonNull(config);
    }
    private void owner(){if(Thread.currentThread()!=owner)throw new IllegalStateException("Analytics collector outside client owner");}
    private void ordered(TimelineStamp stamp){
        Objects.requireNonNull(stamp);if(stamp.timeUs()<start.timeUs()||last!=null&&(stamp.timeUs()<last.timeUs()||stamp.eventSeq()<=last.eventSeq()||stamp.clientTickSeq()<last.clientTickSeq()))throw new IllegalArgumentException("Analytics event order");
    }
    private boolean append(ObservedEvent event){
        ordered(event.stamp());if(events.size()>=config.maxEvents()){overflow=event.stamp();enabled=false;last=event.stamp();return false;}
        events.add(event);last=event.stamp();return true;
    }
    public void resume(TimelineStamp stamp,Long roundId,Long actualRoundStartUs){
        owner();if(closed||overflow!=null)throw new IllegalStateException("Analytics collector closed/overflowed");if(enabled)throw new IllegalStateException("Analytics already enabled");
        CollectionState control=new CollectionState(true,roundId,actualRoundStartUs);
        if(actualRoundStartUs!=null&&(actualRoundStartUs>stamp.timeUs()||actualRoundStartUs<start.timeUs()))throw new IllegalArgumentException("Round start outside logical match");
        if(append(new ObservedEvent(stamp,roundId,control,Quality.OBSERVED,Provenance.DERIVED,"analytics.collection"))){enabled=true;currentRound=roundId;currentRoundStart=actualRoundStartUs;}
    }
    public void pause(TimelineStamp stamp){
        owner();if(!enabled||closed)return;
        append(new ObservedEvent(stamp,currentRound,new CollectionState(false,currentRound,currentRoundStart),Quality.PARTIAL,Provenance.DERIVED,"analytics.collection"));enabled=false;
    }
    public void accept(ObservedEvent event){
        owner();if(!enabled||closed)return;
        if(event.data() instanceof CollectionState)throw new IllegalArgumentException("Use resume/pause for collection controls");
        if(event.data() instanceof Boundary b&&(b.kind()==BoundaryKind.ROUND_START||b.kind()==BoundaryKind.ROUND_END)&&event.roundId()==null)throw new IllegalArgumentException("Round boundary identity missing");
        if(!append(event))return;
        if(event.data() instanceof Boundary boundary){
            if(boundary.kind()==BoundaryKind.ROUND_START&&!Objects.equals(currentRound,event.roundId())){currentRound=event.roundId();currentRoundStart=event.stamp().timeUs();}
            if(boundary.kind()==BoundaryKind.ROUND_END){currentRound=null;currentRoundStart=null;}
        }
    }
    /** Seals immutable telemetry on the owner; metric reduction may then run on a worker. */
    public Archive seal(TimelineStamp stamp,Outcome result,String endReason){
        owner();if(closed)throw new IllegalStateException("Analytics already finished");Objects.requireNonNull(stamp);
        if(stamp.timeUs()<start.timeUs()||last!=null&&(stamp.timeUs()<last.timeUs()||stamp.eventSeq()<last.eventSeq()||stamp.clientTickSeq()<last.clientTickSeq()))throw new IllegalArgumentException("Analytics finish order");
        outcome=Objects.requireNonNull(result);AnalyticsModel.text(endReason,256);reason=endReason;finished=stamp;closed=true;enabled=false;
        return archive();
    }
    public MatchSummary finish(TimelineStamp stamp,Outcome result,String endReason){return regenerate(seal(stamp,result,endReason),config.definitions());}
    public Archive archive(){owner();return new Archive(matchId,selfId,start,config,events,finished,outcome,reason,overflow);}
    public Diagnostics diagnostics(){owner();return new Diagnostics(enabled,closed,events.size(),config.maxEvents(),overflow!=null,events.size()*192L);}
    public void discard(){owner();enabled=false;closed=true;events.clear();currentRound=null;currentRoundStart=null;}
    public static MatchSummary regenerate(Archive archive,MetricDefinitions definitions){return new Reduction(Objects.requireNonNull(archive),Objects.requireNonNull(definitions)).build();}

    private record Interval(long round,long start,long end,int segment) { }
    private record Sample(ObservedEvent event,int segment) { }
    private static final class Round {
        final long id;long start,end;boolean ended,gap,startMarked;Outcome outcome=Outcome.UNKNOWN;
        Round(long id,long start){this.id=id;this.start=start;end=start;}
    }
    private static final class Reduction {
        final Archive archive;final MetricDefinitions definitions;final TimelineStamp end;
        final LinkedHashMap<Long,Round> rounds=new LinkedHashMap<>();final List<Interval> intervals=new ArrayList<>();final List<KeyMoment> moments=new ArrayList<>();
        final NavigableSet<Long> estimateCuts=new TreeSet<>();
        boolean enabled,globalGap;Long current;long opened=-1;int segment;
        Reduction(Archive archive,MetricDefinitions definitions){
            this.archive=archive;this.definitions=definitions;
            for(var event:archive.events())if(event.data() instanceof CoverageGap||event.data() instanceof CollectionState
                    ||event.data() instanceof Boundary b&&(b.kind()==BoundaryKind.LEVEL_CHANGE||b.kind()==BoundaryKind.UNKNOWN||b.kind()==BoundaryKind.CONFLICT)
                    ||event.data() instanceof SelfLife life&&(!life.alive()||life.resurrection()))estimateCuts.add(event.stamp().eventSeq());
            end=archive.finishedAt()!=null?archive.finishedAt():archive.events().isEmpty()?archive.logicalStart():archive.events().getLast().stamp();
        }
        Round round(long id,long start){Round r=rounds.computeIfAbsent(id,key->new Round(key,start));r.start=Math.min(r.start,start);return r;}
        void close(long at){if(opened>=0&&current!=null&&at>opened)intervals.add(new Interval(current,opened,at,segment));opened=-1;segment++;}
        void open(long at){if(enabled&&current!=null)opened=at;}
        void boundary(ObservedEvent event,Boundary b){
            long at=event.stamp().timeUs();
            switch(b.kind()){
                case ROUND_START -> {
                    if(event.roundId()==null)throw new IllegalArgumentException("Round start identity missing");
                    Round existing=rounds.get(event.roundId());
                    if(existing!=null&&(Objects.equals(current,event.roundId())||existing.ended||existing.startMarked)){
                        markRoundStart(existing,event);return;
                    }
                    close(at);if(current!=null){Round previous=rounds.get(current);previous.end=at;previous.ended=true;previous.gap=true;}
                    current=event.roundId();Round next=round(current,at);open(at);markRoundStart(next,event);
                }
                case ROUND_END -> {
                    if(event.roundId()==null)throw new IllegalArgumentException("Round end identity missing");
                    Round r=round(event.roundId(),at);r.end=at;r.ended=true;r.outcome=b.outcome();
                    if(Objects.equals(current,event.roundId())){close(at);current=null;}
                    moments.add(moment(archive,event,MomentKind.ROUND_END,null,Map.of(),"Конец раунда"));
                }
                case MATCH_END,CANCEL,DISCONNECT -> {
                    close(at);if(current!=null){Round r=rounds.get(current);r.end=at;r.ended=true;if(b.kind()!=BoundaryKind.MATCH_END)r.gap=true;}current=null;
                    if(b.kind()!=BoundaryKind.MATCH_END)globalGap=true;
                    moments.add(moment(archive,event,MomentKind.MATCH_END,null,Map.of(),b.kind()==BoundaryKind.MATCH_END?"Конец матча":"Матч прерван"));
                }
                case LEVEL_CHANGE,UNKNOWN,CONFLICT -> gap(at);
                default -> { }
            }
        }
        void markRoundStart(Round round,ObservedEvent event){if(!round.startMarked){round.startMarked=true;moments.add(moment(archive,event,MomentKind.ROUND_START,null,Map.of(),"Начало раунда"));}}
        void gap(long at){close(at);globalGap=true;if(current!=null)rounds.get(current).gap=true;open(at);}
        MatchSummary build(){
            if(end.timeUs()<archive.logicalStart().timeUs())throw new IllegalArgumentException("Archive finish before logical start");
            globalGap=Set.of("INTERRUPTED","SUPERSEDED","END_UNOBSERVED","CANCELLED","PROFILE_CONFLICT").contains(archive.reason());
            TimelineStamp previous=null;
            for(ObservedEvent event:archive.events()){
                TimelineStamp stamp=event.stamp();if(stamp.timeUs()<archive.logicalStart().timeUs()||stamp.timeUs()>end.timeUs()||stamp.eventSeq()>end.eventSeq()
                    ||previous!=null&&(stamp.timeUs()<previous.timeUs()||stamp.eventSeq()<=previous.eventSeq()||stamp.clientTickSeq()<previous.clientTickSeq()))throw new IllegalArgumentException("Archive event order");previous=stamp;
                if(event.data() instanceof CollectionState state){
                    close(stamp.timeUs());enabled=state.enabled();
                    if(enabled&&state.roundId()!=null){
                        if(state.actualRoundStartUs()>stamp.timeUs())throw new IllegalArgumentException("Future archived round start");
                        if(current!=null&&!current.equals(state.roundId())){Round old=rounds.get(current);old.end=state.actualRoundStartUs();old.ended=true;old.gap=true;}
                        current=state.roundId();round(current,state.actualRoundStartUs());
                    }else if(enabled&&current!=null){
                        Round old=rounds.get(current);old.end=stamp.timeUs();old.ended=true;old.gap=true;current=null;
                    }
                    open(stamp.timeUs());
                }else if(event.data() instanceof Boundary b)boundary(event,b);
                else if(event.data() instanceof CoverageGap)gap(stamp.timeUs());
                else if(event.data() instanceof SpatialBoundary){close(stamp.timeUs());open(stamp.timeUs());}
            }
            long collectionEnd=archive.overflowAt()==null?end.timeUs():Math.min(end.timeUs(),archive.overflowAt().timeUs());close(collectionEnd);
            for(Round r:rounds.values())if(!r.ended){r.end=end.timeUs();if(!enabled||archive.overflowAt()!=null)r.gap=true;}
            if(archive.overflowAt()!=null)globalGap=true;
            Map<Long,List<Sample>> byRound=new LinkedHashMap<>();for(long id:rounds.keySet())byRound.put(id,new ArrayList<>());
            List<Sample> all=new ArrayList<>();int cursor=0;
            for(ObservedEvent event:archive.events()){
                if(event.data() instanceof CollectionState||event.data() instanceof Boundary||event.data() instanceof CoverageGap)continue;
                long at=event.stamp().timeUs();while(cursor<intervals.size()&&at>=intervals.get(cursor).end())cursor++;
                if(cursor>=intervals.size())continue;Interval range=intervals.get(cursor);
                if(at<range.start()||event.roundId()==null||event.roundId()!=range.round())continue;
                Sample sample=new Sample(event,range.segment());all.add(sample);byRound.get(range.round()).add(sample);
            }
            List<RoundSummary> summaries=new ArrayList<>();long observed=0,full=0;boolean partial=globalGap;
            for(Round r:rounds.values()){
                long seen=intervals.stream().filter(i->i.round()==r.id).mapToLong(i->i.end()-i.start()).sum();long expected=Math.max(0,r.end-r.start);
                double coverage=r.gap?0:ratio(seen,expected);partial|=coverage<1||r.gap;observed+=seen;full+=expected;
                Stats stats=new Stats(this,byRound.get(r.id),seen,expected,coverage,r.gap);Map<String,MetricResult> values=stats.values();
                values.put("round_duration_s",stats.result((r.end-r.start)/1e6,null,1,"s","Shared monotonic round end minus start",Quality.OBSERVED,Set.of(Provenance.DERIVED)));
                summaries.add(new RoundSummary(r.id,r.start,r.end,r.outcome,coverage,values));
            }
            double coverage=globalGap?0:ratio(observed,full);Stats whole=new Stats(this,all,observed,full,coverage,partial);
            Map<String,MetricResult> values=whole.values();
            values.put("match_duration_s",whole.result((end.timeUs()-archive.logicalStart().timeUs())/1e6,null,1,"s","Shared monotonic match duration; preparation included",Quality.OBSERVED,Set.of(Provenance.DERIVED)));
            whole.putCount(values,"round_count",rounds.size(),"Observed round identities",Boundary.class);
            for(Outcome outcome:List.of(Outcome.WIN,Outcome.LOSS,Outcome.DRAW))whole.putCount(values,switch(outcome){case WIN->"wins";case LOSS->"losses";default->"draws";},rounds.values().stream().filter(r->r.outcome==outcome).count(),"Explicit round outcomes only",Boundary.class);
            moments.addAll(whole.moments());moments.sort(Comparator.comparing(KeyMoment::stamp).thenComparing(KeyMoment::eventId));
            return new MatchSummary(archive.matchId(),archive.selfId(),archive.logicalStart(),end,archive.outcome(),archive.reason(),definitions.metricVersion(),values,summaries,moments,archive,partial);
        }
    }
    private static final class Stats {
        final Reduction reduction;final List<Sample> samples;final long observedUs,fullUs;final double coverage;final boolean partial;
        final List<Sample> attempts=new ArrayList<>(),hits=new ArrayList<>(),pings=new ArrayList<>(),health=new ArrayList<>();
        final Map<Long,Sample> attackBySeq=new HashMap<>(),finals=new HashMap<>(),probables=new HashMap<>();final Set<Long> conflicts=new HashSet<>();
        final Map<Class<?>,EnumSet<Provenance>> sourceMap=new HashMap<>();
        long left,right,swings,ready,unready,unknownCooldown,damageCount,knownDamage,deaths,resurrections,criticalConfirmed,criticalObserved,criticalUnknown;
        double damageAmount,absorptionDelta;boolean ambiguous;Sample minimum,bestCombo,pingRise,highBegin,highEnd;
        final List<Double> distances=new ArrayList<>();final List<Integer> combos=new ArrayList<>();double pingRiseAmount;int comboMax;
        Stats(Reduction reduction,List<Sample> samples,long observedUs,long fullUs,double coverage,boolean partial){
            this.reduction=reduction;this.samples=samples;this.observedUs=observedUs;this.fullUs=fullUs;this.coverage=coverage;this.partial=partial;
            for(Sample s:samples){Observation observation=s.event.data();sourceMap.computeIfAbsent(observation.getClass(),key->EnumSet.noneOf(Provenance.class)).add(s.event.provenance());
                if(observation instanceof AttackAttempt attack){attempts.add(s);attackBySeq.put(s.event.stamp().eventSeq(),s);if(attack.ownCooldown()==null)unknownCooldown++;else if(attack.ownCooldown()>=reduction.definitions.readyCooldown())ready++;else unready++;
                    if(attack.distance()!=null&&attack.formula()==DistanceFormula.CENTER_3D)distances.add(attack.distance());}
            }
            Sample previousHealth=null;
            for(Sample s:samples){Observation observation=s.event.data();
                if(observation instanceof PhysicalClick click&&click.gameplay()){if(click.button()==Button.LEFT)left++;else right++;}
                else if(observation instanceof Swing)swings++;
                else if(observation instanceof HitEvidence hit&&reduction.archive.selfId().equals(hit.actor())){
                    if(hit.attemptEventSeq()==null){if(hit.outcome()==HitOutcome.CONFIRMED)hits.add(s);continue;}
                    Sample attack=attackBySeq.get(hit.attemptEventSeq());
                    if(attack==null||attack.event.stamp().eventSeq()>=s.event.stamp().eventSeq()||attack.segment!=s.segment){ambiguous=true;continue;}
                    if(hit.outcome()==HitOutcome.PROBABLE){probables.putIfAbsent(hit.attemptEventSeq(),s);continue;}
                    Sample old=finals.putIfAbsent(hit.attemptEventSeq(),s);
                    if(old!=null){HitEvidence a=(HitEvidence)old.event.data();if(a.outcome()!=hit.outcome()||!Objects.equals(a.target(),hit.target())){conflicts.add(hit.attemptEventSeq());ambiguous=true;}}
                }else if(observation instanceof SelfHealth own){health.add(s);if(minimum==null||own.health()<((SelfHealth)minimum.event.data()).health())minimum=s;
                    if(previousHealth!=null&&previousHealth.segment==s.segment)absorptionDelta+=own.absorption()-((SelfHealth)previousHealth.event.data()).absorption();previousHealth=s;
                }else if(observation instanceof DamageObserved damage){
                    if(reduction.archive.selfId().equals(damage.target())){damageCount++;if(damage.amount()!=null){knownDamage++;damageAmount+=damage.amount();}}
                    else if(reduction.archive.selfId().equals(damage.actor())&&s.event.quality()==Quality.CONFIRMED)hits.add(s);
                }else if(observation instanceof PingSample)pings.add(s);
                else if(observation instanceof SelfLife life){if(life.resurrection())resurrections++;else if(!life.alive())deaths++;}
                else if(observation instanceof CriticalObserved critical){if(reduction.archive.selfId().equals(critical.actor())){if(critical.confirmed())criticalConfirmed++;else criticalObserved++;}else if(critical.actor()==null)criticalUnknown++;}
            }
            for(var entry:finals.entrySet())if(!conflicts.contains(entry.getKey())&&((HitEvidence)entry.getValue().event.data()).outcome()==HitOutcome.CONFIRMED)hits.add(entry.getValue());
            hits.sort(Comparator.comparing(s->s.event.stamp()));computeCombos();computePingMoments();
        }
        @SafeVarargs final Set<Provenance> sources(Class<? extends Observation>...classes){EnumSet<Provenance> result=EnumSet.of(Provenance.DERIVED);for(var type:classes){var source=sourceMap.get(type);if(source!=null)result.addAll(source);}return result;}
        MetricResult result(Double value,Double denominator,double metricCoverage,String unit,String method,Quality quality,Set<Provenance> sources){
            if(value!=null&&!Double.isFinite(value)){value=null;metricCoverage=0;method+="; aggregate exceeds finite numeric range";}
            return new MetricResult(value,denominator,Math.clamp(metricCoverage,0,1),value==null?Quality.UNKNOWN:partial||ambiguous?Quality.PARTIAL:quality,sources,reduction.definitions.metricVersion(),unit,method);
        }
        @SafeVarargs final void putCount(Map<String,MetricResult> map,String key,long value,String method,Class<? extends Observation>...types){map.put(key,result((double)value,null,coverage,"count",method,Quality.OBSERVED,sources(types)));}
        long classified(HitOutcome outcome){return finals.entrySet().stream().filter(e->!conflicts.contains(e.getKey())&&((HitEvidence)e.getValue().event.data()).outcome()==outcome).count();}
        long probable(){return probables.keySet().stream().filter(key->!finals.containsKey(key)&&!conflicts.contains(key)).count();}
        Map<String,MetricResult> values(){
            Map<String,MetricResult> map=new LinkedHashMap<>();double seconds=observedUs/1e6;
            putCount(map,"attack_attempts",attempts.size(),"Accepted client attack dispatch observations; not physical presses",AttackAttempt.class);
            putCount(map,"swing_observed",swings,"Observed own LocalPlayer swing calls, not hit confirmations",Swing.class);
            putCount(map,"gameplay_clicks_left",left,"Physical LEFT presses classified gameplay, excluding GUI",PhysicalClick.class);putCount(map,"gameplay_clicks_right",right,"Physical RIGHT gameplay presses",PhysicalClick.class);
            putCount(map,"confirmed_hits",hits.size(),"Explicit self-attributed confirmed observations; uncorrelated observations do not classify attempts",HitEvidence.class,DamageObserved.class);
            putCount(map,"confirmed_attempts",classified(HitOutcome.CONFIRMED),"Mutually exclusive correlated confirmed attempt outcomes",HitEvidence.class);
            putCount(map,"probable_hits",probable(),"Correlated probable attempts; not confirmed",HitEvidence.class);
            putCount(map,"proven_misses",classified(HitOutcome.PROVEN_MISS),"Explicit proven misses, never inferred from missing confirmation",HitEvidence.class);
            long unknown=attempts.size()-classified(HitOutcome.CONFIRMED)-classified(HitOutcome.PROVEN_MISS)-probable();putCount(map,"unknown_attempts",unknown,"Exclusive unknown attempt classifications; probable is separate",AttackAttempt.class,HitEvidence.class);
            long verified=classified(HitOutcome.CONFIRMED)+classified(HitOutcome.PROVEN_MISS);long eligible=attempts.stream().filter(s->((AttackAttempt)s.event.data()).eligibleForConfirmedOutcome()).count();
            boolean accuracy=!attempts.isEmpty()&&eligible==attempts.size()&&verified==attempts.size()&&!partial&&!ambiguous&&coverage==1;
            map.put("accuracy_percent",result(accuracy?classified(HitOutcome.CONFIRMED)*100.0/eligible:null,(double)eligible,coverage*ratio(verified,attempts.size()),"%","Confirmed correlated hits / eligible attempts; requires all attempts eligible/final and complete continuity",Quality.CONFIRMED,sources(AttackAttempt.class,HitEvidence.class)));
            for(Button button:Button.values()){
                String id=button==Button.LEFT?"left":"right";long count=button==Button.LEFT?left:right;
                map.put("cps_"+id+"_mean",result(seconds>0?count/seconds:null,seconds,coverage,"press/s","Gameplay physical presses / observed active seconds",Quality.OBSERVED,sources(PhysicalClick.class)));
                map.put("cps_"+id+"_peak",result(seconds>0?(double)peak(button):null,1.0,coverage,"press/s","Peak fixed1s window (t-1000000,t], no cross-segment carry",Quality.OBSERVED,sources(PhysicalClick.class)));
            }
            map.put("attacks_per_second",result(seconds>0?attempts.size()/seconds:null,seconds,coverage,"attempt/s","Client attack dispatches / observed active seconds",Quality.OBSERVED,sources(AttackAttempt.class)));
            map.put("click_to_swing_ratio",result(swings>0?left/(double)swings:null,(double)swings,coverage,"ratio","Gameplay LEFT physical presses / observed own swing calls",Quality.OBSERVED,sources(PhysicalClick.class,Swing.class)));
            putCount(map,"cooldown_ready_attempts",ready,"Observed own pre-dispatch cooldown >= "+reduction.definitions.readyCooldown(),AttackAttempt.class);
            putCount(map,"cooldown_unready_attempts",unready,"Observed own cooldown below ready threshold",AttackAttempt.class);putCount(map,"cooldown_unknown_attempts",unknownCooldown,"Missing own cooldown samples",AttackAttempt.class);
            map.put("cooldown_ready_ratio",result(ready+unready>0?ready/(double)(ready+unready):null,(double)(ready+unready),coverage*ratio(ready+unready,attempts.size()),"ratio","Ready / known own cooldown samples",Quality.OBSERVED,sources(AttackAttempt.class)));
            map.put("attempt_interval_mean_us",result(intervalMean(attempts),intervalCount(attempts),coverage,"us","Adjacent attack dispatch intervals within uninterrupted active segment",Quality.OBSERVED,sources(AttackAttempt.class)));
            map.put("confirmed_hit_interval_mean_us",result(intervalMean(hits),intervalCount(hits),coverage,"us","Adjacent explicit confirmed observations; no interpolation across gaps",Quality.OBSERVED,sources(HitEvidence.class,DamageObserved.class)));
            map.put("observed_distance_mean",result(mean(distances),(double)distances.size(),coverage*ratio(distances.size(),attempts.size()),"blocks","Client-observed CENTER_3D AABB-center distance at dispatch; not server reach",Quality.OBSERVED,sources(AttackAttempt.class)));
            map.put("observed_distance_max",result(distances.stream().mapToDouble(Double::doubleValue).max().isPresent()?Collections.max(distances):null,(double)distances.size(),coverage*ratio(distances.size(),attempts.size()),"blocks","Maximum observed CENTER_3D distance; no guessed samples",Quality.OBSERVED,sources(AttackAttempt.class)));
            boolean comboKnown=!combos.isEmpty();
            map.put("confirmed_combo_max",result(comboKnown?(double)comboMax:null,(double)combos.size(),comboKnown?coverage:0,"hits","Maximum proved observed same-target chain (minimum2); lower bound when partial, never joined across segments; max gap "+reduction.definitions.comboGapUs()+"us",Quality.CONFIRMED,sources(HitEvidence.class)));
            map.put("confirmed_combo_mean",result(comboKnown&&!partial&&!ambiguous?combos.stream().mapToInt(Integer::intValue).average().orElseThrow():null,(double)combos.size(),comboKnown?coverage:0,"hits","Mean length of proved chains of at least2 hits, available only with complete continuity",Quality.CONFIRMED,sources(HitEvidence.class)));
            map.put("self_hp_min",result(minimum==null?null:((SelfHealth)minimum.event.data()).health(),(double)health.size(),coverage,"HP","Minimum actually observed own HP; earliest tie",Quality.OBSERVED,sources(SelfHealth.class)));
            map.put("self_hp_max",result(health.stream().mapToDouble(s->((SelfHealth)s.event.data()).health()).max().isPresent()?health.stream().mapToDouble(s->((SelfHealth)s.event.data()).health()).max().getAsDouble():null,(double)health.size(),coverage,"HP","Maximum observed own HP, not opponent health",Quality.OBSERVED,sources(SelfHealth.class)));
            map.put("absorption_delta",result(health.isEmpty()?null:absorptionDelta,(double)health.size(),coverage,"HP","Consecutive own absorption changes within segments; never inferred damage",Quality.OBSERVED,sources(SelfHealth.class)));
            putCount(map,"received_damage_observations",damageCount,"Explicit damage observations with own target; unknown actor preserved",DamageObserved.class);
            map.put("received_damage_amount",result(damageCount>0&&knownDamage==damageCount?damageAmount:null,(double)damageCount,coverage*ratio(knownDamage,damageCount),"HP","Amount sum only when every observed damage event supplies amount; no HP-delta attribution",Quality.OBSERVED,sources(DamageObserved.class)));
            putCount(map,"self_deaths",deaths,"Explicit own death observations",SelfLife.class);putCount(map,"self_resurrections",resurrections,"Explicit own resurrection/totem observations",SelfLife.class);
            long attributed=criticalConfirmed+criticalObserved;
            map.put("criticals_confirmed",result(attributed==0?null:(double)criticalConfirmed,(double)attributed,coverage*ratio(attributed,attributed+criticalUnknown),"count","Explicit self-attributed critical source only; unknown actor/falling is not proof",Quality.CONFIRMED,sources(CriticalObserved.class)));
            map.put("criticals_observed",result(attributed==0?null:(double)criticalObserved,(double)attributed,coverage*ratio(attributed,attributed+criticalUnknown),"count","Attributed critical indications; absence of attributed observations is N/A",Quality.OBSERVED,sources(CriticalObserved.class)));
            putCount(map,"critical_attribution_unknown",criticalUnknown,"Critical indications with unknown actor, never assigned to self",CriticalObserved.class);
            List<Double> latency=pings.stream().map(s->(double)((PingSample)s.event.data()).milliseconds()).sorted().toList();double pingCoverage=pingCoverage();
            map.put("ping_mean",result(mean(latency),(double)latency.size(),pingCoverage,"ms","Arithmetic mean of actual own latency-update values, not duplicated stale ticks",Quality.OBSERVED,sources(PingSample.class)));
            Double median=latency.isEmpty()?null:latency.size()%2==1?latency.get(latency.size()/2):(latency.get(latency.size()/2-1)+latency.get(latency.size()/2))/2;
            map.put("ping_median",result(median,(double)latency.size(),pingCoverage,"ms","Exact middle value / mean of two middle values",Quality.OBSERVED,sources(PingSample.class)));
            map.put("ping_max",result(latency.isEmpty()?null:latency.getLast(),(double)latency.size(),pingCoverage,"ms","Maximum observed latency update; no causal outcome claim",Quality.OBSERVED,sources(PingSample.class)));
            double jitter=0;long pairs=0;for(int i=1;i<pings.size();i++){Sample a=pings.get(i-1),b=pings.get(i);if(adjacentPing(a,b)){jitter+=Math.abs(((PingSample)b.event.data()).milliseconds()-((PingSample)a.event.data()).milliseconds());pairs++;}}
            map.put("ping_jitter",result(pairs==0?null:jitter/pairs,(double)pairs,pingCoverage,"ms","Mean absolute adjacent observed RTT difference; same segment and <= "+reduction.definitions.pingMaxGapUs()+"us",Quality.OBSERVED,sources(PingSample.class)));
            map.put("active_duration_s",result(observedUs/1e6,fullUs/1e6,coverage,"s","Observed active round intervals; preparation excluded",Quality.OBSERVED,Set.of(Provenance.DERIVED)));
            map.put("incomplete_coverage_fraction",result(fullUs==0?null:1-coverage,fullUs/1e6,coverage,"ratio","1 - known observed active-time coverage; unknown continuity conservatively degrades",Quality.OBSERVED,Set.of(Provenance.DERIVED)));
            if(reduction.definitions.metricVersion().equals("expertpvp.metrics/2"))estimates(map);
            return map;
        }
        /** Retrospective associations, never written back as proven hit/miss classifications. */
        private void estimates(Map<String,MetricResult> map){
            Map<UUID,ArrayDeque<Sample>> pending=new HashMap<>();Set<Long> matched=new HashSet<>();
            Map<Long,UUID> targets=new HashMap<>();
            for(var entry:finals.entrySet())if(!conflicts.contains(entry.getKey())){var hit=(HitEvidence)entry.getValue().event.data();if(hit.outcome()==HitOutcome.CONFIRMED&&hit.target()!=null){matched.add(entry.getKey());targets.put(entry.getKey(),hit.target());}}
            Long previousCut=null,previousRound=null;long window=750_000;Sample previousHealth=null;double healthLoss=0;int healthPairs=0;
            for(Sample sample:samples){
                Long cut=reduction.estimateCuts.floor(sample.event.stamp().eventSeq());
                if(!Objects.equals(previousCut,cut)||!Objects.equals(previousRound,sample.event.roundId())){pending.clear();previousHealth=null;window=750_000;}previousCut=cut;previousRound=sample.event.roundId();
                long now=sample.event.stamp().timeUs();Observation observation=sample.event.data();
                if(observation instanceof PingSample ping)window=Math.clamp(ping.milliseconds()*2000L+200_000,400_000,1_000_000);
                if(observation instanceof AttackAttempt attack&&attack.target()!=null&&!finals.containsKey(sample.event.stamp().eventSeq())&&!conflicts.contains(sample.event.stamp().eventSeq())){var queue=pending.computeIfAbsent(attack.target(),id->new ArrayDeque<>());while(!queue.isEmpty()&&now-queue.peekFirst().event.stamp().timeUs()>1_000_000)queue.removeFirst();queue.addLast(sample);while(queue.size()>128)queue.removeFirst();}
                if(observation instanceof DamageObserved damage&&reduction.archive.selfId().equals(damage.actor())&&!reduction.archive.selfId().equals(damage.target())&&damage.target()!=null){
                    var queue=pending.get(damage.target());if(queue!=null){while(!queue.isEmpty()&&now-queue.peekFirst().event.stamp().timeUs()>window)queue.removeFirst();
                        if(!queue.isEmpty()){Sample attack=queue.removeLast();matched.add(attack.event.stamp().eventSeq());targets.put(attack.event.stamp().eventSeq(),damage.target());}
                    }
                }
                if(observation instanceof SelfHealth health){if(previousHealth!=null){var old=(SelfHealth)previousHealth.event.data();healthLoss+=Math.max(0,old.health()+old.absorption()-health.health()-health.absorption());healthPairs++;}previousHealth=sample;}
                if(observation instanceof SelfLife life&&(!life.alive()||life.resurrection())){pending.clear();previousHealth=null;}
            }
            // Position-sync packets are not evidence of a broken hit sequence. Unknown swings are not proven misses.
            int streak=0,max=0;long previousTime=-1;UUID previousTarget=null;List<Integer> chains=new ArrayList<>();previousCut=null;previousRound=null;
            for(Sample sample:samples){Observation observation=sample.event.data();
                Long cut=reduction.estimateCuts.floor(sample.event.stamp().eventSeq());
                boolean reset=!Objects.equals(previousCut,cut)||!Objects.equals(previousRound,sample.event.roundId())||observation instanceof SelfLife life&&(!life.alive()||life.resurrection())||observation instanceof DamageObserved d&&reduction.archive.selfId().equals(d.target());
                if(reset){if(streak>=2)chains.add(streak);streak=0;previousTarget=null;previousTime=-1;}previousCut=cut;previousRound=sample.event.roundId();
                if(observation instanceof AttackAttempt){long seq=sample.event.stamp().eventSeq();UUID target=targets.get(seq);long time=sample.event.stamp().timeUs();
                    if(!matched.contains(seq))continue;
                    if(streak>0&&Objects.equals(target,previousTarget)&&time-previousTime<=reduction.definitions.comboGapUs())streak++;else{if(streak>=2)chains.add(streak);streak=1;}
                    previousTarget=target;previousTime=time;max=Math.max(max,streak);
                }
            }if(streak>=2)chains.add(streak);
            String method="Оценка: серверный урон от игрока сопоставлен с последней ещё не связанной атакой той же цели в пределах раунда без явного пробела данных; окно 0,4–1 с с учётом пинга (0,75 с без пинга). Обновление координат не обрывает сопоставление. Без ID атаки возможны ошибки; несвязанные атаки не являются доказанными промахами.";
            map.put("estimated_accuracy_percent",result(attempts.isEmpty()?null:matched.size()*100d/attempts.size(),(double)attempts.size(),coverage,"%",method,Quality.PROBABLE,sources(AttackAttempt.class,DamageObserved.class,PingSample.class)));
            map.put("estimated_hits",result((double)matched.size(),(double)attempts.size(),coverage,"count",method,Quality.PROBABLE,sources(AttackAttempt.class,DamageObserved.class)));
            map.put("estimated_unmatched_attempts",result((double)(attempts.size()-matched.size()),(double)attempts.size(),coverage,"count","Оценка: попытки без сопоставленного серверного попадания. Это могут быть промахи, отклонённые атаки или потерянное/задержавшееся подтверждение.",Quality.PROBABLE,sources(AttackAttempt.class,DamageObserved.class)));
            map.put("estimated_combo_max",result(attempts.isEmpty()?null:(double)max,(double)chains.size(),coverage,"hits",method+" Серия прерывается входящим уроном, сменой цели/раунда, пробелом данных или паузой более 3 с; несопоставленный взмах её не обрывает.",Quality.PROBABLE,sources(AttackAttempt.class,DamageObserved.class)));
            map.put("estimated_combo_mean",result(attempts.isEmpty()?null:chains.stream().mapToInt(Integer::intValue).average().orElse(0),(double)chains.size(),coverage,"hits",method,Quality.PROBABLE,sources(AttackAttempt.class,DamageObserved.class)));
            map.put("estimated_received_damage",result(healthPairs==0?null:healthLoss,(double)healthPairs,coverage,"HP","Оценка суммы наблюдаемых падений собственных HP и поглощения внутри непрерывных фрагментов. Одновременное лечение и изменения поглощения влияют на оценку; это не точная сумма DamageEvent.",Quality.PROBABLE,sources(SelfHealth.class)));
        }
        int peak(Button button){ArrayDeque<Long> window=new ArrayDeque<>();int peak=0,previousSegment=-1;for(Sample s:samples)if(s.event.data() instanceof PhysicalClick click&&click.gameplay()&&click.button()==button){if(previousSegment!=s.segment)window.clear();previousSegment=s.segment;long time=s.event.stamp().timeUs();while(!window.isEmpty()&&window.peekFirst()<=time-1_000_000)window.removeFirst();window.addLast(time);peak=Math.max(peak,window.size());}return peak;}
        Double intervalMean(List<Sample> list){double sum=0;int count=0;for(int i=1;i<list.size();i++)if(list.get(i).segment==list.get(i-1).segment){sum+=list.get(i).event.stamp().timeUs()-list.get(i-1).event.stamp().timeUs();count++;}return count==0?null:sum/count;}
        Double intervalCount(List<Sample> list){long count=0;for(int i=1;i<list.size();i++)if(list.get(i).segment==list.get(i-1).segment)count++;return (double)count;}
        void computeCombos(){int length=0,lastSegment=-1;long time=0;UUID target=null;
            for(Sample s:samples){Observation o=s.event.data();boolean reset=o instanceof SpatialBoundary spatial&&(spatial.entity()==null||spatial.entity().equals(reduction.archive.selfId())||spatial.entity().equals(target))||o instanceof DamageObserved damage&&reduction.archive.selfId().equals(damage.target());
                if(o instanceof AttackAttempt){long seq=s.event.stamp().eventSeq();Sample evidence=finals.get(seq);reset|=evidence==null||conflicts.contains(seq)||((HitEvidence)evidence.event.data()).outcome()!=HitOutcome.CONFIRMED;}
                if(reset||lastSegment!=s.segment){if(length>=2)combos.add(length);length=0;target=null;}lastSegment=s.segment;
                if(o instanceof HitEvidence hit&&hit.outcome()==HitOutcome.CONFIRMED&&reduction.archive.selfId().equals(hit.actor())&&hit.target()!=null&&hit.attemptEventSeq()!=null
                    &&finals.get(hit.attemptEventSeq())==s&&!conflicts.contains(hit.attemptEventSeq())&&((AttackAttempt)attackBySeq.get(hit.attemptEventSeq()).event.data()).eligibleForConfirmedOutcome()){
                    if(length>0&&(!hit.target().equals(target)||s.event.stamp().timeUs()-time>reduction.definitions.comboGapUs())){if(length>=2)combos.add(length);length=0;}
                    length++;target=hit.target();time=s.event.stamp().timeUs();if(length>=2&&length>comboMax){comboMax=length;bestCombo=s;}
                }
            }if(length>=2)combos.add(length);
        }
        boolean adjacentPing(Sample a,Sample b){return a.segment==b.segment&&b.event.stamp().timeUs()-a.event.stamp().timeUs()<=reduction.definitions.pingMaxGapUs();}
        void computePingMoments(){int count=0;Sample begin=null,previous=null;long bestDuration=-1;
            for(Sample s:pings){int ms=((PingSample)s.event.data()).milliseconds();if(previous!=null&&adjacentPing(previous,s)){int delta=ms-((PingSample)previous.event.data()).milliseconds();if(delta>=reduction.definitions.pingSpikeDeltaMs()&&delta>pingRiseAmount){pingRiseAmount=delta;pingRise=s;}}
                if(ms>=reduction.definitions.highPingThresholdMs()){
                    if(previous==null||!adjacentPing(previous,s)||((PingSample)previous.event.data()).milliseconds()<reduction.definitions.highPingThresholdMs()){begin=s;count=0;}count++;
                    if(count>=reduction.definitions.minimumHighPingSamples()&&s.event.stamp().timeUs()-begin.event.stamp().timeUs()>bestDuration){highBegin=begin;highEnd=s;bestDuration=s.event.stamp().timeUs()-begin.event.stamp().timeUs();}
                }else{count=0;begin=null;}previous=s;
            }
        }
        double pingCoverage(){if(fullUs==0||partial)return 0;long total=0,lastEnd=-1;int lastSegment=-1;for(Sample s:pings){Interval range=reduction.intervals.stream().filter(i->i.segment()==s.segment).findFirst().orElseThrow();long begin=s.event.stamp().timeUs(),stop=Math.min(range.end(),saturatedAdd(begin,reduction.definitions.pingMaxGapUs()));if(lastSegment!=s.segment){lastEnd=-1;lastSegment=s.segment;}total+=Math.max(0,stop-Math.max(begin,lastEnd));lastEnd=Math.max(lastEnd,stop);}return ratio(total,fullUs);}
        List<KeyMoment> moments(){List<KeyMoment> result=new ArrayList<>();Archive a=reduction.archive;
            if(minimum!=null)result.add(moment(a,minimum.event,MomentKind.MIN_SELF_HP,null,Map.of("health",((SelfHealth)minimum.event.data()).health()),"Минимальное наблюдаемое собственное HP"));
            if(bestCombo!=null){KeyMoment m=moment(a,bestCombo.event,MomentKind.CONFIRMED_COMBO,null,Map.of("hits",(double)comboMax),"Максимальная наблюдаемая подтверждённая серия; при неполном покрытии нижняя граница");
                if(partial||ambiguous)m=new KeyMoment(m.eventId(),m.stamp(),m.roundId(),m.kind(),Quality.PARTIAL,m.provenance(),m.rangeEndUs(),m.sourceEventSeq(),m.numbers(),m.note());result.add(m);}
            if(pingRise!=null)result.add(moment(a,pingRise.event,MomentKind.PING_RISE,null,Map.of("deltaMs",pingRiseAmount),"Наблюдаемый рост пинга; без вывода о причине исхода"));
            if(highBegin!=null)result.add(moment(a,highBegin.event,MomentKind.HIGH_PING_WINDOW,highEnd.event.stamp().timeUs(),Map.of("thresholdMs",(double)reduction.definitions.highPingThresholdMs()),"Окно наблюдаемого высокого пинга"));
            for(Sample s:samples){if(s.event.data() instanceof DamageObserved damage&&a.selfId().equals(damage.target()))result.add(moment(a,s.event,MomentKind.SELF_DAMAGE,null,damage.amount()==null?Map.of():Map.of("amount",damage.amount()),"Наблюдаемое получение урона; неизвестные amount/attacker не восстановлены"));
                if(s.event.data() instanceof SelfLife life&&!life.alive()&&!life.resurrection())result.add(moment(a,s.event,MomentKind.SELF_DEATH,null,Map.of(),"Наблюдаемая собственная смерть"));}
            return result;
        }
    }
    static KeyMoment moment(Archive archive,ObservedEvent event,MomentKind kind,Long end,Map<String,Double> values,String note){
        UUID id=UUID.nameUUIDFromBytes((archive.matchId()+":"+kind+":"+event.stamp().eventSeq()).getBytes(StandardCharsets.UTF_8));
        return new KeyMoment(id,event.stamp(),event.roundId(),kind,event.quality(),Set.of(event.provenance()),end,event.stamp().eventSeq(),values,note);
    }
    private static double ratio(long count,long denominator){return denominator<=0?0:Math.clamp(count/(double)denominator,0,1);}
    private static Double mean(List<Double> values){if(values.isEmpty())return null;double result=0;for(double value:values)result+=value/values.size();return result;}
    private static long saturatedAdd(long a,long b){return a>Long.MAX_VALUE-b?Long.MAX_VALUE:a+b;}
}
