package dev.expertpvp.duel.lifecycle;

import dev.expertpvp.duel.*;
import dev.expertpvp.timeline.MatchTimeline;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.*;
import static dev.expertpvp.duel.DuelEvent.*;
import static dev.expertpvp.duel.lifecycle.LifecycleEvent.*;
import static org.junit.jupiter.api.Assertions.*;

final class MatchLifecycleServiceTest {
    private static final class Fixture {
        final AtomicLong nanos=new AtomicLong();final List<LifecycleEvent> events=new ArrayList<>();
        final MatchLifecycleService service=new MatchLifecycleService(()->new MatchTimeline(nanos::get));
        final DuelProfiles config=new DuelProfiles();final ServerDuelProfile profile=new ServerDuelProfile();
        long input;final UUID self=UUID.randomUUID();
        Fixture(){
            profile.id="own-qa";profile.name="Own QA";profile.addresses.add("qa.invalid");
            rule(Role.MATCH_ACCEPTED,"ACCEPT",ServerDuelProfile.Match.EXACT).startsNewMatch=true;
            rule(Role.MATCH_START,"START",ServerDuelProfile.Match.EXACT);
            rule(Role.ROUND_START,"ROUND {number}",ServerDuelProfile.Match.TEMPLATE);
            rule(Role.ROUND_END,"ROUND END",ServerDuelProfile.Match.EXACT);
            rule(Role.MATCH_END,"END",ServerDuelProfile.Match.EXACT).outcome=Outcome.WIN;
            rule(Role.CANCEL,"CANCEL",ServerDuelProfile.Match.EXACT);
            rule(Role.QUEUE,"{self} QUEUE",ServerDuelProfile.Match.TEMPLATE);
            config.servers.add(profile);service.configure(config);service.connect("qa.invalid",self,"Owner");service.subscribe(events::add);
        }
        ServerDuelProfile.Rule rule(Role role,String pattern,ServerDuelProfile.Match mode){var r=new ServerDuelProfile.Rule(DuelEvent.Source.SYSTEM,role,pattern,mode);profile.rules.add(r);return r;}
        void configure(){service.configure(config);}
        void say(String text){nanos.addAndGet(1_000_000);service.observe(new DuelEvent(++input,nanos.get()/1_000_000,DuelEvent.Source.SYSTEM,Change.APPEARED,text));}
        long count(Kind kind){return events.stream().filter(e->e.kind()==kind).count();}
    }
    @Test void bo1Bo3Bo5AndOpenNDoNotConfuseRoundEndWithMatchEnd(){
        for(int rounds:new int[]{1,3,5,7,1024}){
            Fixture f=new Fixture();f.say("ACCEPT");UUID match=f.service.snapshot().matchId();f.say("START");
            for(int round=1;round<=rounds;round++){
                f.say("ROUND "+round);assertEquals(round,f.service.snapshot().roundsStarted());
                f.say("ROUND END");assertTrue(f.service.snapshot().active());assertEquals(0,f.count(Kind.MATCH_END));
            }
            f.say("END");assertEquals(rounds,f.count(Kind.ROUND_START));assertEquals(rounds,f.count(Kind.ROUND_END));assertEquals(1,f.count(Kind.MATCH_END));
            assertEquals(Outcome.WIN,f.service.snapshot().outcome());assertFalse(f.service.snapshot().partial());
            assertTrue(f.events.stream().allMatch(event->match.equals(event.matchId())));
            for(int i=1;i<f.events.size();i++)assertTrue(f.events.get(i).stamp().eventSeq()>f.events.get(i-1).stamp().eventSeq());
        }
    }
    @Test void remoteRoundCapQuarantinesMatchOnceAndSuppressesLaterChurn(){
        Fixture f=new Fixture();f.say("START");UUID match=f.service.snapshot().matchId();
        for(long round=1;round<=MatchLifecycleService.MAX_ROUNDS_PER_MATCH;round++){f.say("ROUND "+round);f.say("ROUND END");}
        assertEquals(MatchLifecycleService.MAX_ROUNDS_PER_MATCH,f.count(Kind.ROUND_START));
        assertEquals(MatchLifecycleService.MAX_ROUNDS_PER_MATCH,f.count(Kind.ROUND_END));
        f.say("ROUND "+(MatchLifecycleService.MAX_ROUNDS_PER_MATCH+1));
        LifecycleEvent limited=f.events.getLast();assertEquals(Kind.CANCEL,limited.kind());assertEquals(match,limited.matchId());
        assertEquals(EndReason.RESOURCE_LIMIT,limited.reason());assertTrue(limited.partial());assertFalse(f.service.snapshot().active());
        int published=f.events.size();f.say("ROUND END");f.say("ROUND "+(MatchLifecycleService.MAX_ROUNDS_PER_MATCH+2));
        assertEquals(published,f.events.size(),"Quarantined round traffic must not publish more lifecycle work");
    }
    @Test void supersessionClosesUnknownAndNeverWaitsForATtl(){
        Fixture f=new Fixture();f.say("ACCEPT");f.say("START");UUID old=f.service.snapshot().matchId();
        f.nanos.addAndGet(24L*60*60*1_000_000_000);f.say("unrelated system line");assertTrue(f.service.snapshot().active());assertEquals(0,f.count(Kind.MATCH_END));
        f.say("ACCEPT");LifecycleEvent end=f.events.stream().filter(e->e.kind()==Kind.MATCH_END).findFirst().orElseThrow();
        assertEquals(old,end.matchId());assertEquals(Outcome.UNKNOWN,end.outcome());assertEquals(EndReason.SUPERSEDED,end.reason());assertTrue(end.partial());
        assertNotEquals(old,f.service.snapshot().matchId());assertEquals(MatchSnapshot.State.PREPARING,f.service.snapshot().state());
    }
    @Test void missingRoundEndIsPartialAndNotAnInventedOutcome(){
        Fixture f=new Fixture();f.say("START");f.say("ROUND 2");
        LifecycleEvent end=f.events.stream().filter(e->e.kind()==Kind.ROUND_END).findFirst().orElseThrow();
        assertEquals(EndReason.END_UNOBSERVED,end.reason());assertEquals(Outcome.UNKNOWN,end.outcome());assertTrue(end.partial());assertTrue(f.service.snapshot().active());
    }
    @Test void notificationSwitchDoesNotResetOrSuppressTheCommonLifecycle(){
        Fixture template=new Fixture();AtomicBoolean enabled=new AtomicBoolean(false);List<DuelDetector.Alert> alerts=new ArrayList<>();List<LifecycleEvent> life=new ArrayList<>();
        DuelDetector detector=new DuelDetector(alerts::add,enabled::get,()->0);detector.configure(template.config);detector.connect("qa.invalid","Owner");detector.lifecycle().subscribe(life::add);
        detector.observe(new DuelEvent(1,0,DuelEvent.Source.SYSTEM,Change.APPEARED,"START"));assertTrue(alerts.isEmpty());assertTrue(detector.lifecycle().snapshot().active());assertEquals(2,life.size());
        enabled.set(true);detector.observe(new DuelEvent(2,1,DuelEvent.Source.SYSTEM,Change.APPEARED,"START"));assertTrue(alerts.isEmpty(),"Sound toggle must not rearm an existing start");
        detector.observe(new DuelEvent(3,2,DuelEvent.Source.SYSTEM,Change.APPEARED,"ACCEPT"));detector.observe(new DuelEvent(4,3,DuelEvent.Source.SYSTEM,Change.APPEARED,"START"));assertEquals(1,alerts.size());
    }
    @Test void freshQueueEvidenceSurvivesSupersessionButOldQueueCannotAuthorizeAnotherMatch(){
        Fixture f=new Fixture();f.profile.sequence=ServerDuelProfile.Sequence.QUEUE_COUNTDOWN_START;
        f.rule(Role.COUNTDOWN,"COUNTDOWN",ServerDuelProfile.Match.EXACT);f.configure();
        f.say("Owner QUEUE");f.say("COUNTDOWN");f.say("ACCEPT");f.say("START");UUID first=f.service.snapshot().matchId();
        f.say("ACCEPT");assertEquals(first,f.service.snapshot().matchId(),"Prior match queue evidence was already consumed");
        f.say("Owner QUEUE");f.say("COUNTDOWN");f.say("ACCEPT");UUID second=f.service.snapshot().matchId();assertNotEquals(first,second);
        f.say("START");assertEquals(MatchSnapshot.State.ACTIVE,f.service.snapshot().state());assertEquals(2,f.count(Kind.MATCH_START));
    }
    @Test void conflictingOutcomeRulesAreIndependentOfListOrder(){
        for(boolean reverse:new boolean[]{false,true}){
            Fixture f=new Fixture();f.rule(Role.MATCH_END,"END",ServerDuelProfile.Match.EXACT).outcome=Outcome.LOSS;if(reverse)Collections.reverse(f.profile.rules);f.configure();
            f.say("START");f.say("END");assertEquals(1,f.count(Kind.CONFLICT));assertEquals(0,f.count(Kind.MATCH_END));assertTrue(f.service.snapshot().active());assertTrue(f.service.snapshot().partial());
        }
    }
    @Test void profileVersionIsFrozenAndEpochIsNotAMatchBoundary(){
        Fixture f=new Fixture();f.say("START");UUID match=f.service.snapshot().matchId();
        DuelProfiles next=DuelWorkspace.copy(f.config);next.servers.getFirst().profileVersion=2;
        next.servers.getFirst().rules.stream().filter(r->r.role==Role.MATCH_START).findFirst().orElseThrow().pattern="NEW START";
        f.service.configure(next);f.service.levelChanged(17L);assertEquals(match,f.service.snapshot().matchId());assertEquals(1,f.service.snapshot().profile().version());assertEquals(0,f.count(Kind.MATCH_END));
        f.say("ROUND END");f.say("END");f.say("ACCEPT");f.say("NEW START");assertEquals(2,f.service.snapshot().profile().version());assertNotEquals(match,f.service.snapshot().matchId());
    }
    @Test void manualUnknownServerAndDisconnectRetainHonestIdentity(){
        Fixture f=new Fixture();f.service.connect("unknown.invalid",f.self,"Old Name");f.say("START");assertEquals(0,f.count(Kind.MATCH_START));assertEquals(1,f.count(Kind.UNKNOWN));
        f.service.manualStart();UUID match=f.service.snapshot().matchId();assertEquals(1,f.count(Kind.MANUAL_START));assertEquals(1,f.service.snapshot().roundsStarted());
        f.service.participants(List.of(new Participant(f.self,"Renamed")));f.service.disconnect();LifecycleEvent end=f.events.getLast();
        assertEquals(Kind.DISCONNECT,end.kind());assertEquals(match,end.matchId());assertEquals(EndReason.INTERRUPTED,end.reason());assertEquals(Outcome.UNKNOWN,end.outcome());
        assertEquals(f.self,end.participants().getFirst().uuid());assertEquals("Renamed",end.participants().getFirst().displayName());
    }
    @Test void oneFailingSubscriberCannotStopAnotherOrTheStateMachine(){
        Fixture f=new Fixture();AtomicInteger good=new AtomicInteger();f.service.subscribe(event->{throw new IllegalStateException("injected consumer failure");});f.service.subscribe(event->good.incrementAndGet());
        assertDoesNotThrow(()->f.say("START"));assertEquals(2,good.get());assertTrue(f.service.snapshot().active());assertEquals(1,f.service.subscriberFailures());
    }
    @Test void boundedMatcherReturnsCapturesWithoutChangingLegacyBooleanMeaning(){
        DuelText.Matcher matcher=new DuelText.Matcher("Round {number} for {name}: {self}",true);
        DuelText.MatchResult result=matcher.matchResult("Round 005 for Opponent_1: Owner","Owner",true);
        assertNotNull(result);assertEquals(List.of("005"),result.numbers());assertEquals(List.of("opponent_1"),result.names());assertTrue(result.selfMatched());
        assertTrue(matcher.matches("Round 005 for Opponent_1: Owner","Owner",true));assertNull(matcher.matchResult("Round x for Opponent_1: Owner","Owner",true));
    }
}
