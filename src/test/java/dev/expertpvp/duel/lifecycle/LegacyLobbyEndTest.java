package dev.expertpvp.duel.lifecycle;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.duel.*;
import dev.expertpvp.timeline.MatchTimeline;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static dev.expertpvp.duel.lifecycle.LifecycleEvent.*;

final class LegacyLobbyEndTest {
 private static final class Fixture {
  final AtomicLong clock=new AtomicLong();final List<LifecycleEvent> events=new ArrayList<>();final DuelProfiles profiles=DuelProfiles.defaults(new ClientConfig());
  final MatchLifecycleService service=new MatchLifecycleService(()->new MatchTimeline(clock::get),clock::get);long input;
  Fixture(){service.configure(profiles);service.connect("play.pvplegacy.net",null,"Owner");service.subscribe(events::add);say("Round 1 has started.");}
  void say(String message){service.observe(new DuelEvent(++input,clock.get()/1_000_000,DuelEvent.Source.SYSTEM,DuelEvent.Change.APPEARED,message));}
  long ends(){return events.stream().filter(e->e.kind()==Kind.MATCH_END).count();}
 }
 @Test void exactLobbyMessageWaits2500msAndDuplicatesDoNotExtend(){var f=new Fixture();f.say("Welcome back to the lobby.");assertTrue(f.service.snapshot().active());assertEquals(0,f.ends());f.clock.set(1_000_000_000L);f.say("Welcome back to the lobby.");f.clock.set(2_499_000_000L);f.service.clientTick(1);assertTrue(f.service.snapshot().active());f.clock.set(2_500_000_000L);f.service.clientTick(2);assertFalse(f.service.snapshot().active());assertEquals(1,f.ends());f.service.clientTick(3);assertEquals(1,f.ends());}
 @Test void newAcceptedDuelFlushesOnlyTheOldMatch(){var f=new Fixture();UUID first=f.service.snapshot().matchId();f.say("Welcome back to the lobby.");f.say("You can use \"/leave\" to leave the game.");UUID next=f.service.snapshot().matchId();assertNotEquals(first,next);assertEquals(1,f.ends());f.clock.set(9_000_000_000L);f.service.clientTick(1);assertTrue(f.service.snapshot().active());assertEquals(next,f.service.snapshot().matchId());assertEquals(1,f.ends());}
 @Test void laterLobbyMessageDoesNotReplaceKnownPendingOutcome(){var f=new Fixture();f.say("Owner has won the game!");f.clock.set(4_000_000_000L);f.service.clientTick(1);assertTrue(f.service.snapshot().active());assertEquals(0,f.ends());f.say("Welcome back to the lobby.");f.clock.set(6_499_000_000L);f.service.clientTick(2);assertEquals(0,f.ends());f.clock.set(6_500_000_000L);f.service.clientTick(3);assertEquals(Outcome.WIN,f.service.snapshot().outcome());assertEquals(1,f.ends());}
 @Test void disconnectCancelsPendingFinalization(){var f=new Fixture();f.say("Welcome back to the lobby.");f.service.disconnect();f.clock.set(9_000_000_000L);f.service.clientTick(1);assertEquals(0,f.ends());assertEquals(1,f.events.stream().filter(e->e.kind()==Kind.DISCONNECT).count());}
 @Test void playerChatCannotImitateLobbySignal(){var f=new Fixture();f.say("<Opponent> Welcome back to the lobby.");f.clock.set(9_000_000_000L);f.service.clientTick(1);assertTrue(f.service.snapshot().active());assertEquals(0,f.ends());}
 @Test void existingProfileGetsOnlyOneLobbyRuleAndKeepsCustomRules(){var f=new Fixture();var p=f.profiles.servers.getFirst();p.builtinRevision=2;p.rules.removeIf(r->r.pattern.equals("Welcome back to the lobby."));String id=p.rules.getFirst().id;p.rules.getFirst().pattern="CUSTOM QUEUE";assertTrue(f.profiles.upgradeBuiltins(new ClientConfig()));assertFalse(f.profiles.upgradeBuiltins(new ClientConfig()));assertEquals(id,p.rules.getFirst().id);assertEquals("CUSTOM QUEUE",p.rules.getFirst().pattern);assertEquals(1,p.rules.stream().filter(r->r.pattern.equals("Welcome back to the lobby.")).count());}
}
