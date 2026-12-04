package dev.expertpvp.replay.independent.p3;

import dev.expertpvp.duel.*;
import dev.expertpvp.duel.lifecycle.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static dev.expertpvp.duel.lifecycle.LifecycleEvent.*;
import static org.junit.jupiter.api.Assertions.*;

/** Written-contract expected histories; QA phrases are not invented PvP Legacy server rules. */
final class IndependentP3LifecycleTest {
    @Test void match01_02_03_bo1_bo3_bo5_andOpenNCloseOnlyOnReliableMatchEnd(){
        for(int rounds:new int[]{1,3,5,7}){
            var f=new P3LifecycleFixture();f.start();UUID match=f.service.snapshot().matchId();
            for(int round=1;round<=rounds;round++){
                f.say("QA ROUND "+round);assertEquals(round,f.service.snapshot().roundsStarted());
                f.say("QA ROUND END");assertTrue(f.service.snapshot().active(),"RoundEnd prematurely closed BO"+rounds);
                assertEquals(match,f.service.snapshot().matchId());assertTrue(f.kinds(Kind.MATCH_END).isEmpty());
            }
            f.say("QA END");assertEquals(rounds,f.kinds(Kind.ROUND_START).size());assertEquals(rounds,f.kinds(Kind.ROUND_END).size());assertEquals(1,f.kinds(Kind.MATCH_END).size());
            assertEquals(Outcome.WIN,f.kinds(Kind.MATCH_END).getFirst().outcome());assertEquals(EndReason.OBSERVED,f.kinds(Kind.MATCH_END).getFirst().reason());
            assertEquals(List.of(match),f.events.stream().filter(event->event.matchId()!=null).map(LifecycleEvent::matchId).distinct().toList());
            assertEquals(java.util.stream.LongStream.rangeClosed(1,rounds).boxed().toList(),f.kinds(Kind.ROUND_START).stream().map(LifecycleEvent::roundId).toList());
        }
    }

    @Test void match04_07_noTimeoutOrRoundEndCanInventAnOutcome(){
        var f=new P3LifecycleFixture();f.start();UUID match=f.service.snapshot().matchId();f.say("QA ROUND END");f.advanceHours(24);
        assertTrue(f.service.snapshot().active());assertEquals(match,f.service.snapshot().matchId());assertEquals(Outcome.UNKNOWN,f.service.snapshot().outcome());
        assertTrue(f.kinds(Kind.MATCH_END).isEmpty());f.service.manualFinish(Outcome.UNKNOWN);
        assertEquals(1,f.kinds(Kind.MANUAL_END).size());assertEquals(Outcome.UNKNOWN,f.kinds(Kind.MANUAL_END).getFirst().outcome());assertEquals(EndReason.MANUAL,f.kinds(Kind.MANUAL_END).getFirst().reason());
    }

    @Test void match05_newReliableAcceptedSupersedesMissingEndWithoutFictitiousVictory(){
        var f=new P3LifecycleFixture();f.start();UUID old=f.service.snapshot().matchId();f.say("QA ACCEPTED");
        UUID next=f.service.snapshot().matchId();assertNotEquals(old,next);assertTrue(f.service.snapshot().active());
        var terminal=f.events.stream().filter(event->Objects.equals(old,event.matchId())&&event.kind()==Kind.MATCH_END).findFirst().orElseThrow();
        assertTrue(Set.of(EndReason.SUPERSEDED,EndReason.END_UNOBSERVED).contains(terminal.reason()));assertTrue(terminal.partial());assertEquals(Outcome.UNKNOWN,terminal.outcome());
    }

    @Test void match06_worldEpochBoundaryPreservesLogicalMatchAndRound(){
        var f=new P3LifecycleFixture();f.start();UUID match=f.service.snapshot().matchId();Long round=f.service.snapshot().roundId();
        f.nanos.addAndGet(1_000_000);f.service.levelChanged(12L);
        assertEquals(match,f.service.snapshot().matchId());assertEquals(round,f.service.snapshot().roundId());assertTrue(f.service.snapshot().active());
        var change=f.kinds(Kind.LEVEL_CHANGE).getLast();assertEquals(12L,change.epochId());assertEquals(match,change.matchId());assertTrue(f.kinds(Kind.MATCH_END).isEmpty());
    }

    @Test void match08_disconnectIsExplicitInterruptionWithUnknownOutcome(){
        var f=new P3LifecycleFixture();f.start();UUID match=f.service.snapshot().matchId();f.service.disconnect();
        var boundary=f.kinds(Kind.DISCONNECT).getLast();assertEquals(match,boundary.matchId());assertEquals(Outcome.UNKNOWN,boundary.outcome());assertEquals(EndReason.INTERRUPTED,boundary.reason());assertTrue(boundary.partial());
        assertFalse(f.service.snapshot().active());assertFalse(f.events.stream().anyMatch(event->event.outcome()==Outcome.LOSS));
    }

    @Test void match09_unmatchedProfileAndForeignPlayerChatCannotStartConfirmedMatch(){
        var f=new P3LifecycleFixture();f.service.connect("different.invalid",P3LifecycleFixture.SELF,"Self");f.say("QA START");assertFalse(f.service.snapshot().active());
        f.profile.rules.stream().filter(rule->rule.id.equals("start")).findFirst().orElseThrow().match=ServerDuelProfile.Match.CONTAINS;f.service.configure(f.profiles);
        f.service.connect("qa.invalid",P3LifecycleFixture.SELF,"Self");f.say("<RandomPlayer> QA START");assertFalse(f.service.snapshot().active());
        assertTrue(f.kinds(Kind.MATCH_START).isEmpty());
    }

    @Test void match10_futureProfileVersionCannotRewriteHistoricalBoundaryMetadata(){
        var f=new P3LifecycleFixture();f.start();f.say("QA ROUND END");f.say("QA END");var original=List.copyOf(f.events);
        f.profile.profileVersion=8;f.service.configure(f.profiles);f.start();
        assertEquals(7,original.stream().filter(event->event.profile()!=null).findFirst().orElseThrow().profile().version());
        assertEquals(8,f.service.snapshot().profile().version());
        assertEquals(original,f.events.subList(0,original.size()));
    }

    @Test void match10_profileUpdateDuringActiveMatchAppliesOnlyToNextMatch(){
        var f=new P3LifecycleFixture();f.start();UUID old=f.service.snapshot().matchId();
        f.profile.profileVersion=8;f.profile.rules.stream().filter(rule->rule.id.equals("end")).findFirst().orElseThrow().pattern="QA END V8";f.service.configure(f.profiles);
        assertEquals(7,f.service.snapshot().profile().version());f.say("QA END");assertFalse(f.service.snapshot().active());assertEquals(old,f.kinds(Kind.MATCH_END).getLast().matchId());assertEquals(7,f.kinds(Kind.MATCH_END).getLast().profile().version());
        f.start();assertEquals(8,f.service.snapshot().profile().version());f.say("QA END");assertTrue(f.service.snapshot().active());f.say("QA END V8");assertFalse(f.service.snapshot().active());assertEquals(8,f.kinds(Kind.MATCH_END).getLast().profile().version());
    }

    @Test void match11_conflictingSameInputOutcomesAreVisibleAndCannotChooseConvenientRuleOrder(){
        for(boolean reverse:new boolean[]{false,true}){
            var f=new P3LifecycleFixture();f.rule("win",DuelEvent.Role.MATCH_END,"QA CONFLICT",ServerDuelProfile.Match.EXACT,Outcome.WIN);f.rule("loss",DuelEvent.Role.MATCH_END,"QA CONFLICT",ServerDuelProfile.Match.EXACT,Outcome.LOSS);
            if(reverse)Collections.reverse(f.profile.rules);f.service.configure(f.profiles);f.start();f.say("QA CONFLICT");
            assertFalse(f.kinds(Kind.CONFLICT).isEmpty());assertTrue(f.kinds(Kind.MATCH_END).isEmpty());assertTrue(f.service.snapshot().active());assertTrue(f.service.snapshot().partial());assertEquals(Outcome.UNKNOWN,f.service.snapshot().outcome());
        }
    }

    @Test void match14_identityIsUuidEvenWhenDisplayNameChangesOrTwoNamesCoincide(){
        var f=new P3LifecycleFixture();f.start();UUID match=f.service.snapshot().matchId();
        f.service.participants(List.of(new Participant(P3LifecycleFixture.SELF,"Same"),new Participant(P3LifecycleFixture.OTHER,"Same")));f.say("QA ROUND END");
        var first=f.kinds(Kind.ROUND_END).getLast();assertEquals(Set.of(P3LifecycleFixture.SELF,P3LifecycleFixture.OTHER),new HashSet<>(first.participants().stream().map(Participant::uuid).toList()));
        f.service.participants(List.of(new Participant(P3LifecycleFixture.SELF,"Renamed"),new Participant(P3LifecycleFixture.OTHER,"OtherRenamed")));f.say("QA ROUND 2");
        assertEquals(match,f.service.snapshot().matchId());assertEquals(P3LifecycleFixture.OTHER,f.kinds(Kind.ROUND_START).getLast().participants().get(1).uuid());assertEquals("OtherRenamed",f.kinds(Kind.ROUND_START).getLast().participants().get(1).displayName());
    }

    @Test void match15_genericManualStartAndEndNeedNoServerPhrases(){
        var f=new P3LifecycleFixture();f.service.connect("unrecognised.invalid",P3LifecycleFixture.SELF,"Self");f.service.manualStart();
        assertTrue(f.service.snapshot().active());assertEquals(1,f.service.snapshot().roundsStarted());assertEquals(1,f.kinds(Kind.MANUAL_START).size());
        assertEquals(Source.MANUAL,f.kinds(Kind.MANUAL_START).getFirst().evidence().source());f.service.manualFinish(Outcome.UNKNOWN);assertFalse(f.service.snapshot().active());assertEquals(Outcome.UNKNOWN,f.kinds(Kind.MANUAL_END).getLast().outcome());
    }

    @Test void lifecycleUsesOneStableOrderedNamespaceAndEvidenceInputReferences(){
        var f=new P3LifecycleFixture();f.start();f.say("QA ROUND END");f.say("QA ROUND 2");f.say("QA ROUND END");f.say("QA END");
        long sequence=0,time=0;for(var event:f.events){assertTrue(event.stamp().eventSeq()>sequence);assertTrue(event.stamp().timeUs()>=time);sequence=event.stamp().eventSeq();time=event.stamp().timeUs();assertEquals(7,event.profile().version());assertNotNull(event.evidence().sourceInputId());assertTrue(event.evidence().confidence()>0);}
        assertEquals(f.events.size(),f.events.stream().map(event->event.stamp().eventSeq()).distinct().count());
    }
}
