package dev.expertpvp.duel.lifecycle;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.duel.*;
import dev.expertpvp.timeline.*;
import java.util.*;
import java.util.function.*;
import static dev.expertpvp.duel.DuelEvent.Role;
import static dev.expertpvp.duel.lifecycle.LifecycleEvent.*;

/** One client-owned, passive parser/reducer. Notification preferences never participate in its state. */
public final class MatchLifecycleService {
    public static final long MAX_ROUNDS_PER_MATCH=1024;
    private record CompiledRule(String id,DuelEvent.Source source,DuelEvent.Change change,Role role,
                                ServerDuelProfile.Match match,boolean newMatch,int priority,float confidence,
                                Outcome outcome,DuelText.Matcher matcher) { }
    private record Profile(ServerDuelProfile source,ProfileRef ref,ServerDuelProfile.Sequence sequence,boolean manualOnly,List<CompiledRule> rules) { }
    private record Hit(CompiledRule rule,DuelText.MatchResult result) { }
    private static final class Match {
        final UUID id=UUID.randomUUID();final EventTimeline timeline;final Profile profile;
        long round,roundsEnded;Long epoch,startedUs,endedUs;boolean roundActive,closed,partial;
        String serverRoundKey;Outcome outcome=Outcome.UNKNOWN;
        Set<String> ownTeams=Set.of();boolean resultAnnounced,resultConflict;
        Match(EventTimeline timeline,Profile profile){this.timeline=timeline;this.profile=profile;}
    }
    private final Thread owner=Thread.currentThread();
    private final Supplier<EventTimeline> timelines;
    private final EventTimeline idleTimeline;
    private final List<Consumer<LifecycleEvent>> listeners=new ArrayList<>();
    private final DuelStateMachine machine=new DuelStateMachine();
    private DuelProfiles profiles=DuelProfiles.defaults(new ClientConfig());
    private Profile selected;private Match current;
    private String address="",self="",explanation="idle";
    private String loginName="";private Set<String> observedOwnTeams=Set.of();
    private UUID selfUuid;private List<Participant> participants=List.of();
    private MatchSnapshot.State state=MatchSnapshot.State.IDLE;
    private long clientTick;private boolean sawQueue,sawCountdown,newQueue,unknownPublished,profileConflict;
    private long subscriberFailures;private String lastSubscriberError="";
    private record PendingEnd(UUID matchId,long deadline,Outcome outcome,Evidence evidence){}
    private PendingEnd pendingEnd;
    private final LongSupplier monotonicNanos;

    public MatchLifecycleService(){this(MatchTimeline::new);}
    public MatchLifecycleService(Supplier<EventTimeline> timelineFactory){this(timelineFactory,System::nanoTime);}
    public MatchLifecycleService(Supplier<EventTimeline> timelineFactory,LongSupplier clock){timelines=Objects.requireNonNull(timelineFactory);idleTimeline=Objects.requireNonNull(timelines.get());monotonicNanos=Objects.requireNonNull(clock);}
    private void owner(){if(Thread.currentThread()!=owner)throw new IllegalStateException("Lifecycle outside client owner");}
    public AutoCloseable subscribe(Consumer<LifecycleEvent> listener){
        owner();Objects.requireNonNull(listener);if(listeners.size()>=16)throw new IllegalStateException("Lifecycle subscriber cap16");
        listeners.add(listener);return ()->{owner();listeners.remove(listener);};
    }
    public DuelStateMachine machine(){owner();return machine;}
    public ServerDuelProfile server(){owner();return selected!=null?selected.source():live()?current.profile.source():null;}
    public ServerDuelProfile profileFor(ProfileRef reference){
        owner();if(reference==null)return null;
        if(selected!=null&&selected.ref().equals(reference))return selected.source();
        return current!=null&&current.profile.ref().equals(reference)?current.profile.source():null;
    }
    public String explanation(){owner();return explanation;}
    public long subscriberFailures(){owner();return subscriberFailures;}
    public String lastSubscriberError(){owner();return lastSubscriberError;}
    public boolean supported(){owner();return selected!=null&&!address.isBlank();}
    public EventTimeline timeline(){owner();return current==null?idleTimeline:current.timeline;}
    public void clientTick(long sequence){owner();if(sequence<clientTick)throw new IllegalArgumentException("Lifecycle tick moved backwards");clientTick=sequence;if(pendingEnd!=null&&monotonicNanos.getAsLong()>=pendingEnd.deadline())completePendingEnd();}
    private void completePendingEnd(){var end=pendingEnd;pendingEnd=null;if(end!=null&&live()&&current.id.equals(end.matchId()))close(Kind.MATCH_END,EndReason.OBSERVED,end.outcome(),false,end.evidence());}
    private void scheduleEnd(Outcome outcome,Evidence evidence){
        if(pendingEnd==null)pendingEnd=new PendingEnd(current.id,monotonicNanos.getAsLong()+2_500_000_000L,outcome,evidence);
        else if(outcome!=Outcome.UNKNOWN)pendingEnd=new PendingEnd(current.id,pendingEnd.deadline(),outcome,evidence);
        explanation="ending_after_teleport";
    }
    public void teamIdentity(Collection<String> aliases){owner();if(aliases.size()>16)throw new IllegalArgumentException("Team alias cap16");observedOwnTeams=LegacyOutcomeResolver.teams(aliases);if(live()&&!current.resultAnnounced&&!observedOwnTeams.isEmpty())current.ownTeams=observedOwnTeams;}
    private Outcome result(DuelEvent event,Hit hit,boolean round){return hit.rule().outcome()!=Outcome.UNKNOWN?hit.rule().outcome():LegacyOutcomeResolver.resolve(event.text(),loginName,current.ownTeams,round);}
    private void rememberResult(Outcome outcome,Evidence evidence){
        current.resultAnnounced=true;
        if(!current.resultConflict&&outcome!=Outcome.UNKNOWN){
            if(current.outcome!=Outcome.UNKNOWN&&current.outcome!=outcome){current.resultConflict=true;current.outcome=Outcome.UNKNOWN;current.partial=true;}
            else current.outcome=outcome;
        }
        if(pendingEnd!=null)pendingEnd=new PendingEnd(current.id,pendingEnd.deadline(),current.outcome,evidence);
    }
    public List<Participant> participants(){owner();return participants;}
    public void participants(List<Participant> known){
        owner();if(known.size()>16)throw new IllegalArgumentException("Participant cap16");
        Set<UUID> unique=new HashSet<>();for(Participant p:known)if(!unique.add(p.uuid()))throw new IllegalArgumentException("Duplicate participant UUID");
        participants=List.copyOf(known);
        if(selfUuid!=null)for(Participant p:participants)if(selfUuid.equals(p.uuid())&&p.displayName()!=null)self=p.displayName();
    }
    public void configure(DuelProfiles next){owner();next.validate();profiles=next;select();}
    public void connect(String serverAddress,UUID ownUuid,String ownName){
        owner();if(live())disconnect();address=serverAddress==null?"":serverAddress;self=ownName==null?"":ownName;loginName=self;observedOwnTeams=Set.of();selfUuid=ownUuid;
        current=null;pendingEnd=null;machine.reset();state=MatchSnapshot.State.IDLE;sawQueue=sawCountdown=newQueue=unknownPublished=false;
        participants=ownUuid==null?List.of():List.of(new Participant(ownUuid,self));select();
    }
    public void disconnect(){
        owner();if(live())close(Kind.DISCONNECT,EndReason.INTERRUPTED,current.outcome,true,evidence(Source.CONNECTION,"",null,1));
        address="";self="";selfUuid=null;selected=null;machine.reset();sawQueue=sawCountdown=newQueue=false;
        if(current==null)state=MatchSnapshot.State.IDLE;explanation="disconnected";
    }
    /** User-requested detector reset ends an active logical match explicitly, never silently. */
    public void reset(){
        owner();if(live())close(Kind.CANCEL,EndReason.MANUAL,Outcome.UNKNOWN,true,evidence(Source.MANUAL,"",null,1));
        machine.reset();sawQueue=sawCountdown=newQueue=false;if(!live())state=MatchSnapshot.State.IDLE;explanation="idle";
    }
    private boolean live(){return current!=null&&!current.closed;}
    private void select(){
        ServerDuelProfile next=null;int best=-1,priority=Integer.MIN_VALUE;boolean conflict=false;
        for(ServerDuelProfile candidate:profiles.servers)if(candidate.enabled){
            int score=-1;for(String pattern:candidate.addresses)score=Math.max(score,ServerAddressMatcher.score(pattern,address));
            if(score<0)continue;
            if(score>best||score==best&&candidate.priority>priority){best=score;priority=candidate.priority;next=candidate;conflict=false;}
            else if(score==best&&candidate.priority==priority&&next!=null&&!candidate.id.equals(next.id))conflict=true;
        }
        profileConflict=conflict;selected=conflict||next==null?null:compile(next);unknownPublished=false;
        if(!live()){machine.reset();sawQueue=sawCountdown=newQueue=false;state=MatchSnapshot.State.IDLE;explanation=conflict?"profile_conflict":next==null?"unsupported":"idle";}
    }
    private static Profile compile(ServerDuelProfile source){
        List<CompiledRule> rules=new ArrayList<>();for(ServerDuelProfile.Rule r:source.rules)if(r.enabled)
            rules.add(new CompiledRule(r.id,r.source,r.change,r.role,r.match,r.startsNewMatch,r.priority,r.confidence,r.outcome,r.compile()));
        return new Profile(source,new ProfileRef(source.id,source.profileVersion),source.sequence,source.manualOnly,List.copyOf(rules));
    }
    public void observe(DuelEvent event){
        owner();Objects.requireNonNull(event);if(event.source()==DuelEvent.Source.MARKER)return;
        if((event.source()==DuelEvent.Source.SYSTEM||event.source()==DuelEvent.Source.ACTIONBAR)&&DuelText.playerLine(event.text()))return;
        Profile profile=live()?current.profile:selected;
        if(profile==null||address.isBlank()){
            explanation=profileConflict?"profile_conflict":"unsupported";
            if(!unknownPublished){unknownPublished=true;publish(profileConflict?Kind.CONFLICT:Kind.UNKNOWN,null,Outcome.UNKNOWN,EndReason.PROFILE_CONFLICT,true,
                    evidence(source(event.source()),"",event.id(),0));}return;
        }
        if(profile.manualOnly()){explanation="manual_only";return;}
        EnumMap<Role,Hit> matched=new EnumMap<>(Role.class);int best=Integer.MIN_VALUE;boolean newMatchBoundary=false,sameRoleConflict=false;
        for(CompiledRule rule:profile.rules())if(rule.source()==event.source()&&rule.change()==event.change()){
            DuelText.MatchResult result=rule.matcher().matchResult(event.text(),self,rule.match()==ServerDuelProfile.Match.EXACT);if(result==null)continue;
            if(rule.priority()>best){best=rule.priority();matched.clear();newMatchBoundary=false;sameRoleConflict=false;}
            if(rule.priority()==best){Hit previous=matched.putIfAbsent(rule.role(),new Hit(rule,result));
                if(rule.role()==Role.MATCH_ACCEPTED&&rule.newMatch())newMatchBoundary=true;
                if(previous!=null&&rule.role()==Role.MATCH_ACCEPTED&&rule.newMatch()&&!previous.rule().newMatch())matched.put(rule.role(),new Hit(rule,result));
                if(previous!=null&&previous.rule().outcome()!=Outcome.UNKNOWN&&rule.outcome()!=Outcome.UNKNOWN&&previous.rule().outcome()!=rule.outcome())sameRoleConflict=true;}
        }
        if(matched.isEmpty()){explanation="no_match";return;}
        if(sameRoleConflict||conflicting(matched)){
            explanation="conflict";if(live())current.partial=true;Hit hit=matched.values().iterator().next();
            publish(Kind.CONFLICT,currentRound(),Outcome.UNKNOWN,EndReason.PROFILE_CONFLICT,true,from(event,hit));return;
        }
        if(matched.containsKey(Role.CANCEL)){Hit hit=matched.get(Role.CANCEL);if(live())close(Kind.CANCEL,EndReason.CANCELLED,Outcome.UNKNOWN,true,from(event,hit));
            machine.reset();sawQueue=sawCountdown=newQueue=false;state=MatchSnapshot.State.CANCELLED;explanation="cancelled";return;}
        if(matched.containsKey(Role.MATCH_END)){Hit hit=matched.get(Role.MATCH_END);if(live()){
            if(current.profile.ref().id().equals("pvplegacy")){
                if(event.source()==DuelEvent.Source.SYSTEM&&LegacyOutcomeResolver.lobby(event.text()))scheduleEnd(current.outcome,from(event,hit));
                else {Outcome outcome=result(event,hit,false);rememberResult(outcome,from(event,hit));endRound(from(event,hit),outcome,EndReason.OBSERVED,false);explanation="awaiting_lobby";}
                return;
            }
            close(Kind.MATCH_END,EndReason.OBSERVED,hit.rule().outcome(),false,from(event,hit));}explanation="ended";return;}
        if(live()&&(pendingEnd!=null||current.resultAnnounced)&&(matched.containsKey(Role.MATCH_ACCEPTED)||matched.containsKey(Role.MATCH_START)||matched.containsKey(Role.QUEUE)))close(Kind.MATCH_END,EndReason.SUPERSEDED,current.outcome,true,evidence(Source.SYSTEM,"superseded-before-lobby",event.id(),1));
        if(pendingEnd!=null||live()&&current.resultAnnounced)return;
        if(matched.containsKey(Role.ROUND_END)){Hit hit=matched.get(Role.ROUND_END);endRound(from(event,hit),live()&&current.profile.ref().id().equals("pvplegacy")?result(event,hit,true):hit.rule().outcome(),EndReason.OBSERVED,false);explanation="round_ended";}
        if(matched.containsKey(Role.QUEUE)){
            sawQueue=true;newQueue=live();sawCountdown=false;machine.reset();machine.accept(DuelStateMachine.Signal.QUEUE,event.millis());if(!live())state=MatchSnapshot.State.QUEUED;explanation="queued";
        }
        if(matched.containsKey(Role.COUNTDOWN)){
            if(profile.sequence()!=ServerDuelProfile.Sequence.QUEUE_COUNTDOWN_START||sawQueue)sawCountdown=true;
            machine.accept(DuelStateMachine.Signal.COUNTDOWN,event.millis());if(!live())state=MatchSnapshot.State.COUNTDOWN;explanation="countdown";
        }
        if(matched.containsKey(Role.MATCH_ACCEPTED)){
            Hit hit=matched.get(Role.MATCH_ACCEPTED);boolean explicit=newMatchBoundary;
            if(live()){
                if(newQueue||state==MatchSnapshot.State.ACTIVE&&explicit){
                    if(!evidenceReady(profile))return;boolean queue=sawQueue,countdown=sawCountdown;
                    close(Kind.MATCH_END,EndReason.SUPERSEDED,Outcome.UNKNOWN,true,from(event,hit));sawQueue=queue;sawCountdown=countdown;
                }
                else{explanation="duplicate";return;}
            }else if(!evidenceReady(profile))return;
            open(profile);machine.accept(DuelStateMachine.Signal.ACCEPT,event.millis());state=MatchSnapshot.State.PREPARING;
            publish(Kind.ACCEPTED,null,Outcome.UNKNOWN,EndReason.NONE,hit.rule().confidence()<1,from(event,hit));explanation="accepted";newQueue=false;return;
        }
        if(matched.containsKey(Role.MATCH_START)){
            Hit hit=matched.get(Role.MATCH_START);if(live()&&state==MatchSnapshot.State.ACTIVE&&!newQueue){explanation="duplicate";return;}
            if(!evidenceReady(profile))return;if(live()&&newQueue)close(Kind.MATCH_END,EndReason.SUPERSEDED,Outcome.UNKNOWN,true,from(event,hit));
            if(!live())open(profile);startMatch(hit,from(event,hit),Kind.MATCH_START,event.millis());explanation="started";return;
        }
        if(matched.containsKey(Role.ROUND_START)&&live()&&state==MatchSnapshot.State.ACTIVE){
            Hit hit=matched.get(Role.ROUND_START);String key=roundKey(hit);
            if(current.roundActive){
                if(key==null||Objects.equals(key,current.serverRoundKey)){explanation="duplicate";return;}
                endRound(from(event,hit),Outcome.UNKNOWN,EndReason.END_UNOBSERVED,true);
            }
            if(current.round>=MAX_ROUNDS_PER_MATCH){
                close(Kind.CANCEL,EndReason.RESOURCE_LIMIT,Outcome.UNKNOWN,true,from(event,hit));explanation="round_limit";return;
            }
            startRound(key,from(event,hit));explanation="round_started";
        }
    }
    private static boolean conflicting(Map<Role,Hit> hits){
        boolean cancel=hits.containsKey(Role.CANCEL),end=hits.containsKey(Role.MATCH_END);
        if(cancel)return hits.size()>1;
        if(end)return hits.keySet().stream().anyMatch(role->role!=Role.MATCH_END&&role!=Role.ROUND_END);
        return hits.containsKey(Role.ROUND_END)&&(hits.containsKey(Role.MATCH_START)||hits.containsKey(Role.ROUND_START)||hits.containsKey(Role.MATCH_ACCEPTED));
    }
    private boolean evidenceReady(Profile profile){
        boolean queue=profile.sequence()==ServerDuelProfile.Sequence.QUEUE_START||profile.sequence()==ServerDuelProfile.Sequence.QUEUE_COUNTDOWN_START;
        boolean countdown=profile.sequence()==ServerDuelProfile.Sequence.COUNTDOWN_START||profile.sequence()==ServerDuelProfile.Sequence.QUEUE_COUNTDOWN_START;
        if(queue&&!sawQueue){explanation="need_queue";return false;}if(countdown&&!sawCountdown){explanation="need_countdown";return false;}return true;
    }
    private void open(Profile profile){current=new Match(Objects.requireNonNull(timelines.get()),profile);current.ownTeams=observedOwnTeams;state=MatchSnapshot.State.PREPARING;machine.reset();}
    private void startMatch(Hit hit,Evidence evidence,Kind kind,long millis){
        state=MatchSnapshot.State.ACTIVE;machine.accept(DuelStateMachine.Signal.START,millis);newQueue=false;
        current.round=1;current.roundActive=true;current.serverRoundKey=hit==null?"1":Objects.requireNonNullElse(roundKey(hit),"1");
        LifecycleEvent boundary=publish(kind,1L,Outcome.UNKNOWN,EndReason.NONE,evidence.confidence()<1,evidence);current.startedUs=boundary.stamp().timeUs();
        publish(Kind.ROUND_START,1L,Outcome.UNKNOWN,EndReason.NONE,evidence.confidence()<1,evidence);
        sawQueue=sawCountdown=false;
    }
    private void startRound(String key,Evidence evidence){
        current.round=Math.addExact(current.round,1);current.roundActive=true;current.serverRoundKey=key;
        machine.accept(DuelStateMachine.Signal.ROUND_START,0);publish(Kind.ROUND_START,current.round,Outcome.UNKNOWN,EndReason.NONE,evidence.confidence()<1,evidence);
    }
    private void endRound(Evidence evidence,Outcome outcome,EndReason reason,boolean partial){
        if(!live()||!current.roundActive)return;current.roundActive=false;current.roundsEnded++;
        machine.accept(DuelStateMachine.Signal.ROUND_END,0);publish(Kind.ROUND_END,current.round,outcome,reason,partial||evidence.confidence()<1,evidence);
    }
    private void close(Kind kind,EndReason reason,Outcome outcome,boolean partial,Evidence evidence){
        pendingEnd=null;
        if(!live())return;if(current.roundActive)endRound(evidence,Outcome.UNKNOWN,reason,partial);
        LifecycleEvent end=publish(kind,currentRound(),outcome,reason,partial||evidence.confidence()<1,evidence);
        current.outcome=outcome;current.endedUs=end.stamp().timeUs();current.closed=true;
        state=kind==Kind.DISCONNECT?MatchSnapshot.State.INTERRUPTED:kind==Kind.CANCEL?MatchSnapshot.State.CANCELLED:MatchSnapshot.State.ENDED;
        machine.accept(DuelStateMachine.Signal.END,0);sawQueue=sawCountdown=newQueue=false;
    }
    public void manualStart(){
        owner();Evidence evidence=evidence(Source.MANUAL,"manual-start",null,1);
        if(live())close(Kind.MATCH_END,EndReason.SUPERSEDED,Outcome.UNKNOWN,true,evidence);
        Profile profile=selected!=null?selected:manualProfile();open(profile);startMatch(null,evidence,Kind.MANUAL_START,0);explanation="manual_started";
    }
    public void manualFinish(Outcome outcome){owner();close(Kind.MANUAL_END,EndReason.MANUAL,Objects.requireNonNull(outcome),true,evidence(Source.MANUAL,"manual-end",null,1));explanation="manual_ended";}
    public void levelChanged(Long epochId){
        owner();if(epochId!=null&&epochId<1)throw new IllegalArgumentException("Epoch must be positive");
        if(live()){current.epoch=epochId;current.partial=true;publish(Kind.LEVEL_CHANGE,currentRound(),Outcome.UNKNOWN,EndReason.LEVEL_CHANGE,true,evidence(Source.LEVEL,"",null,1));}
    }
    private static Profile manualProfile(){ServerDuelProfile profile=new ServerDuelProfile();profile.id="generic-manual";profile.name="Generic Manual";profile.manualOnly=true;return compile(profile);}
    private static String roundKey(Hit hit){return hit.result().numbers().isEmpty()?null:Long.toString(Long.parseLong(hit.result().numbers().getFirst()));}
    private Long currentRound(){return current==null||current.round==0?null:current.round;}
    private LifecycleEvent publish(Kind kind,Long round,Outcome outcome,EndReason reason,boolean partial,Evidence evidence){
        Match context=current!=null&&!current.closed?current:null;
        EventTimeline timeline=context==null?idleTimeline:context.timeline;TimelineStamp stamp=timeline.next(clientTick);
        if(context!=null)context.partial|=partial;
        LifecycleEvent event=new LifecycleEvent(kind,context==null?null:context.id,round,context==null?null:context.epoch,stamp,
                context==null?selected==null?null:selected.ref():context.profile.ref(),evidence,participants,outcome,reason,partial||context!=null&&context.partial);
        // Bounded snapshot permits a subscriber to unsubscribe without invalidating fanout iteration.
        for(Consumer<LifecycleEvent> listener:List.copyOf(listeners))try{listener.accept(event);}catch(RuntimeException failure){
            listeners.remove(listener);if(subscriberFailures<Long.MAX_VALUE)subscriberFailures++;
            String detail=failure.toString();lastSubscriberError=detail.substring(0,Math.min(detail.length(),256));
        }
        return event;
    }
    private static Evidence from(DuelEvent event,Hit hit){return evidence(source(event.source()),hit.rule().id(),event.id(),hit.rule().confidence());}
    private static Evidence evidence(Source source,String rule,Long id,float confidence){return new Evidence(source,rule,id,confidence);}
    private static Source source(DuelEvent.Source source){return switch(source){case SYSTEM->Source.SYSTEM;case TITLE->Source.TITLE;case SUBTITLE->Source.SUBTITLE;case ACTIONBAR->Source.ACTIONBAR;case SCOREBOARD->Source.SCOREBOARD;case MARKER->Source.MANUAL;};}
    public MatchSnapshot snapshot(){
        owner();return new MatchSnapshot(state,current==null?null:current.id,currentRound(),current==null?null:current.epoch,current!=null&&current.roundActive,
                current==null?0:current.round,current==null?0:current.roundsEnded,current==null?null:current.startedUs,current==null?null:current.endedUs,
                current==null?Outcome.UNKNOWN:current.outcome,current!=null&&current.partial,current==null?selected==null?null:selected.ref():current.profile.ref(),explanation);
    }
}
