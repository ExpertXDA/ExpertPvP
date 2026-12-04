package dev.expertpvp.duel.lifecycle;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.duel.*;
import dev.expertpvp.timeline.MatchTimeline;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static dev.expertpvp.duel.lifecycle.LifecycleEvent.*;
import static org.junit.jupiter.api.Assertions.*;

final class LegacyOutcomeTest {
 private static final class Fixture {
  final AtomicLong clock=new AtomicLong();final MatchLifecycleService service=new MatchLifecycleService(()->new MatchTimeline(clock::get),clock::get);
  final List<LifecycleEvent> events=new ArrayList<>();long input;
  Fixture(){service.configure(DuelProfiles.defaults(new ClientConfig()));service.connect("play.pvplegacy.net",UUID.randomUUID(),"ExpertX_DA");service.subscribe(events::add);say("Round 1 has started.");}
  void say(String text){service.observe(new DuelEvent(++input,clock.get()/1_000_000,DuelEvent.Source.SYSTEM,DuelEvent.Change.APPEARED,text));}
  void lobby(){say("Welcome back to the lobby.");clock.addAndGet(2_500_000_000L);service.clientTick(++input);}
  long ends(){return events.stream().filter(e->e.kind()==Kind.MATCH_END).count();}
 }
 @Test void actualOwnVictoryWaitsIndefinitelyForLobby(){var f=new Fixture();f.say("\nExpertX_DA has won the game!\n");assertEquals(Outcome.WIN,f.service.snapshot().outcome());assertFalse(f.service.snapshot().roundActive());f.clock.set(60_000_000_000L);f.service.clientTick(1);assertTrue(f.service.snapshot().active());assertEquals(0,f.ends());f.lobby();assertFalse(f.service.snapshot().active());assertEquals(1,f.ends());assertEquals(Outcome.WIN,f.events.getLast().outcome());}
 @Test void actualOpponentVictoryIsLoss(){var f=new Fixture();f.say("\nYaka_Yaka has won the game!\n");f.lobby();assertEquals(Outcome.LOSS,f.service.snapshot().outcome());}
 @Test void drawsResolveWithoutWinnerAndUnknownLobbyDoesNotOverwrite(){var f=new Fixture();f.say("The game was a draw!");assertEquals(Outcome.DRAW,f.service.snapshot().outcome());f.lobby();assertEquals(Outcome.DRAW,f.service.snapshot().outcome());}
 @Test void roundWinnerIsNotMatchWinner(){var f=new Fixture();f.say("\nExpertX_DA has won the round.\nThey need to win 1 more round to win.\n");assertTrue(f.service.snapshot().active());assertEquals(0,f.ends());assertEquals(Outcome.WIN,f.events.getLast().outcome());f.say("Round 2 has started.");assertEquals(2,f.service.snapshot().roundsStarted());f.say("Opponent has won the game!");f.lobby();assertEquals(Outcome.LOSS,f.service.snapshot().outcome());}
 @Test void teamWinAndLossUseObservedTeamIdentity(){for(String team:List.of("Red Team","Blue Team")){var f=new Fixture();f.service.teamIdentity(List.of(team));f.say("\n§cRed Team has won the game!\n");f.service.teamIdentity(List.of("Lobby Team"));f.lobby();assertEquals(team.equals("Red Team")?Outcome.WIN:Outcome.LOSS,f.service.snapshot().outcome());}}
 @Test void unknownTeamDoesNotBecomeAnInventedLoss(){var f=new Fixture();f.say("Red Team has won the game!");f.lobby();assertEquals(Outcome.UNKNOWN,f.service.snapshot().outcome());}
 @Test void genericLobbyScoreboardTeamIsNotOwnCombatTeam(){var f=new Fixture();f.service.teamIdentity(List.of("Lobby Team","Players Team"));f.say("Red Team has won the game!");f.lobby();assertEquals(Outcome.UNKNOWN,f.service.snapshot().outcome());}
 @Test void playerChatAndUnanchoredQuotesCannotInventVictory(){var f=new Fixture();f.say("<Opponent> ExpertX_DA has won the game!");assertEquals(Outcome.UNKNOWN,f.service.snapshot().outcome());f.say("Notice: ExpertX_DA has won the game!");f.lobby();assertEquals(Outcome.UNKNOWN,f.service.snapshot().outcome());}
 @Test void supersedingBeforeLobbyRetainsResultAndNeverObservesALobbyEnd(){var f=new Fixture();f.say("ExpertX_DA has won the game!");UUID old=f.service.snapshot().matchId();f.say("You can use \"/leave\" to leave the game.");assertNotEquals(old,f.service.snapshot().matchId());assertTrue(f.service.snapshot().active());var end=f.events.stream().filter(e->e.kind()==Kind.MATCH_END).findFirst().orElseThrow();assertEquals(Outcome.WIN,end.outcome());assertEquals(EndReason.SUPERSEDED,end.reason());f.clock.set(10_000_000_000L);f.service.clientTick(1);assertTrue(f.service.snapshot().active());assertEquals(1,f.ends());}
 @Test void contradictoryResultMessagesRemainUnknownAndPartial(){var f=new Fixture();f.say("ExpertX_DA has won the game!");f.say("Opponent has won the game!");f.say("ExpertX_DA has won the game!");f.lobby();assertEquals(Outcome.UNKNOWN,f.service.snapshot().outcome());assertTrue(f.service.snapshot().partial());}
 @Test void disconnectRetainsServerResultWithoutNormalMatchEnd(){var f=new Fixture();f.say("ExpertX_DA has won the game!");f.service.disconnect();assertEquals(Kind.DISCONNECT,f.events.getLast().kind());assertEquals(Outcome.WIN,f.events.getLast().outcome());assertEquals(0,f.ends());}
 @Test void lobbyCanArriveBeforeResultWithoutLosingDelayedOutcome(){var f=new Fixture();f.say("Welcome back to the lobby.");f.clock.set(1_000_000_000L);f.say("ExpertX_DA has won the game!");f.clock.set(2_500_000_000L);f.service.clientTick(1);assertEquals(1,f.ends());assertEquals(Outcome.WIN,f.service.snapshot().outcome());}
 @Test void existingSavedUnknownDrawRulesAreMigratedButCustomOutcomeIsPreserved(){var p=DuelProfiles.defaults(new ClientConfig());var s=p.servers.getFirst();s.builtinRevision=3;var draw=s.rules.stream().filter(r->r.pattern.equals("game was a draw")).findFirst().orElseThrow();draw.outcome=Outcome.UNKNOWN;var custom=new ServerDuelProfile.Rule(DuelEvent.Source.SYSTEM,DuelEvent.Role.MATCH_END,"CUSTOM",ServerDuelProfile.Match.EXACT);custom.outcome=Outcome.WIN;s.rules.add(custom);int version=s.profileVersion;assertTrue(p.upgradeBuiltins(new ClientConfig()));assertEquals(Outcome.DRAW,draw.outcome);assertEquals(Outcome.WIN,custom.outcome);assertEquals(version+1,s.profileVersion);assertFalse(p.upgradeBuiltins(new ClientConfig()));}
}
