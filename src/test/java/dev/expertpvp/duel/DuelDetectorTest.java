package dev.expertpvp.duel;

import dev.expertpvp.config.ClientConfig;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;
import static dev.expertpvp.duel.DuelEvent.*;

class DuelDetectorTest {
    private static final class Fixture {
        final AtomicLong now=new AtomicLong();
        final List<DuelDetector.Alert> alerts=new ArrayList<>();
        final DuelProfiles config=DuelProfiles.defaults(new ClientConfig());
        final ServerDuelProfile profile=config.servers.getFirst();
        final DuelDetector detector=new DuelDetector((DuelDetector.Alert a)->alerts.add(a),()->true,now::get);
        Fixture(){profile.notification.notifyAt=ServerDuelProfile.NotifyAt.START;detector.configure(config);detector.connect("play.pvplegacy.net:25565","ExpertX_DA");}
        void say(String text){detector.observe(new DuelEvent(now.incrementAndGet(),now.get(),Source.SYSTEM,Change.APPEARED,text));}
        void configure(){detector.configure(config);}
    }
    @Test void firstRoundStartsMatchWithoutInventedQueueMessages(){
        var f=new Fixture();f.say("Round 1 has started.");
        assertEquals(1,f.alerts.size());assertEquals(Role.MATCH_START,f.alerts.getFirst().role());
        for(int i=0;i<100;i++)f.say("Round 1 has started.");
        assertEquals(1,f.alerts.size());assertEquals("duplicate",f.detector.explanation());
    }
    @Test void nextAcceptedDuelNotifiesEvenWhenPreviousEndWasMissed(){
        var f=new Fixture();f.profile.notification.notifyAt=ServerDuelProfile.NotifyAt.ACCEPTED;f.configure();
        String accepted="You can use \"/leave\" to leave the game.";
        f.say(accepted);f.say("Round 1 has started.");assertEquals(1,f.alerts.size());
        f.say(accepted);assertEquals(2,f.alerts.size());assertEquals(DuelStateMachine.State.PREPARING,f.detector.machine().state());
        f.say(accepted);f.say("Game starting in 3 seconds.");f.say("Round 1 has started.");assertEquals(2,f.alerts.size());
    }
    @Test void explicitNewQueueRearmsButRoundCountdownDoesNot(){
        var f=new Fixture();f.profile.notification.notifyAt=ServerDuelProfile.NotifyAt.ACCEPTED;f.configure();
        f.say("Game starting in 3 seconds.");f.say("Round 1 has started.");
        f.say("Game starting in 3 seconds.");f.say("Round 2 has started.");assertEquals(1,f.alerts.size());
        f.say("SomeoneElse has joined the queue.");f.say("Game starting in 3 seconds.");assertEquals(1,f.alerts.size());
        f.say("ExpertX_DA has joined the queue.");f.say("Game starting in 3 seconds.");assertEquals(2,f.alerts.size());
    }
    @Test void newMatchBoundaryIsIndependentOfRuleOrderAndQueueCanReplaceAbandonedPreparation(){
        var f=new Fixture();f.profile.notification.notifyAt=ServerDuelProfile.NotifyAt.ACCEPTED;
        var primary=f.profile.rules.stream().filter(r->r.startsNewMatch).findFirst().orElseThrow();
        f.profile.rules.remove(primary);f.profile.rules.add(primary);f.configure();
        f.say("Game starting in 3 seconds.");f.say("Round 1 has started.");
        f.say("Game starting in 3 seconds. You can use \"/leave\" to leave the game.");assertEquals(2,f.alerts.size());
        f.say("ExpertX_DA has joined the queue.");f.say("Game starting in 3 seconds.");assertEquals(3,f.alerts.size());
    }
    @Test void acceptedPreparationNotifiesBeforeRoundOneAndNeverRepeatsAtCombatStart(){
        for(String preparation:List.of("You can use \"/leave\" to leave the game.","Game starting in 5 seconds.","Game is starting in 3 seconds.")){
            var f=new Fixture();f.profile.notification.notifyAt=ServerDuelProfile.NotifyAt.ACCEPTED;f.configure();
            f.say("OtherPlayer wants to duel you.");f.say("ExpertX_DA has joined the queue.");assertTrue(f.alerts.isEmpty());
            f.say(preparation);assertEquals(1,f.alerts.size());assertEquals(Role.MATCH_ACCEPTED,f.alerts.getFirst().role());
            assertEquals(DuelStateMachine.State.PREPARING,f.detector.machine().state());
            f.say("Game is starting in 2 seconds.");f.say("Game is starting in 1 seconds.");
            f.say("Round 1 has started.");f.say("Round 1 has started.");assertEquals(1,f.alerts.size());
            f.say("Round 2 has started.");assertEquals(1,f.alerts.size());
        }
    }
    @Test void acceptedModeNeverFallsBackToLateRoundOne(){
        var f=new Fixture();f.profile.notification.notifyAt=ServerDuelProfile.NotifyAt.ACCEPTED;f.configure();
        f.say("Round 1 has started.");f.say("Game is starting in 2 seconds.");assertTrue(f.alerts.isEmpty());
    }
    @Test void acceptedCancellationAndNextMatchRearmWithoutTimer(){
        var f=new Fixture();f.profile.notification.notifyAt=ServerDuelProfile.NotifyAt.ACCEPTED;f.configure();
        f.say("Game is starting in 3 seconds.");f.now.addAndGet(3_600_000);
        f.say("Game is starting in 2 seconds.");assertEquals(1,f.alerts.size());
        f.say("Game failed to start.");f.say("Game is starting in 3 seconds.");assertEquals(2,f.alerts.size());
        f.say("Round 1 has started.");f.say("ExpertX_DA won the game.");f.say("Game starting in 3 seconds.");assertEquals(3,f.alerts.size());
    }
    @Test void acceptedModeCanNotifyLaterRoundsButSkipsFirstRound(){
        var f=new Fixture();f.profile.notification.notifyAt=ServerDuelProfile.NotifyAt.ACCEPTED;f.profile.notification.rounds=true;f.configure();
        f.say("Game is starting in 3 seconds.");f.say("Round 1 has started.");assertEquals(1,f.alerts.size());
        f.say("Round 2 has started.");assertEquals(2,f.alerts.size());assertEquals(Role.ROUND_START,f.alerts.getLast().role());
    }
    @Test void queueSurvivesHoursAndExplicitCancellationIsRequired(){
        var f=new Fixture();f.profile.sequence=ServerDuelProfile.Sequence.QUEUE_COUNTDOWN_START;f.configure();
        f.say("ExpertX_DA has joined the queue.");
        f.now.addAndGet(3_600_000);assertEquals(DuelStateMachine.State.QUEUED,f.detector.machine().state());
        f.say("Game is starting in 3 seconds.");f.now.addAndGet(120_000);f.say("Round 1 has started.");
        assertEquals(1,f.alerts.size());
    }
    @Test void cancelledQueueCannotSatisfyLaterStart(){
        for(String cancellation:List.of("You have left the queue.","The host has left the queue.","Game failed to start.")){
            var f=new Fixture();f.profile.sequence=ServerDuelProfile.Sequence.QUEUE_START;f.configure();
            f.say("ExpertX_DA has joined the queue.");f.say(cancellation);f.say("Round 1 has started.");
            assertTrue(f.alerts.isEmpty(),cancellation);assertEquals("need_queue",f.detector.explanation());
        }
    }
    @Test void anotherPlayersQueueEntryDoesNotCount(){
        var f=new Fixture();f.profile.sequence=ServerDuelProfile.Sequence.QUEUE_START;f.configure();
        f.say("SomeoneElse has joined the queue.");f.say("Round 1 has started.");
        assertTrue(f.alerts.isEmpty());
    }
    @Test void requiredStagesMustArriveInOrder(){
        var f=new Fixture();f.profile.sequence=ServerDuelProfile.Sequence.QUEUE_COUNTDOWN_START;f.configure();
        f.say("Game is starting in 3 seconds.");f.say("ExpertX_DA has joined the queue.");f.say("Round 1 has started.");
        assertTrue(f.alerts.isEmpty());assertEquals("need_countdown",f.detector.explanation());
        f.say("Game starting in 2 seconds.");f.say("Round 1 has started.");assertEquals(1,f.alerts.size());
    }
    @Test void matchAndRoundOverlappingRulesDoNotDoubleNotify(){
        var f=new Fixture();f.profile.notification.rounds=true;f.configure();
        f.say("Round 1 has started.");assertEquals(1,f.alerts.size());
        f.say("Round 2 has started.");assertEquals(2,f.alerts.size());
        for(int i=0;i<12;i++)f.say("Round 2 has started.");
        assertEquals(2,f.alerts.size());f.say("Round 3 has started.");assertEquals(3,f.alerts.size());
        assertEquals(Role.ROUND_START,f.alerts.get(1).role());
    }
    @Test void roundsOffByDefaultButNextMatchCanNotify(){
        var f=new Fixture();f.say("Round 1 has started.");f.say("Round 2 has started.");
        assertEquals(1,f.alerts.size());f.say("ExpertX_DA won the game.");f.say("Round 1 has started.");
        assertEquals(2,f.alerts.size());
    }
    @Test void customLiteralStartAndChannelWorkWithoutBuiltins(){
        var f=new Fixture();f.profile.addresses=List.of("example.org:25566");f.profile.rules.clear();
        f.profile.rules.add(new ServerDuelProfile.Rule(Source.ACTIONBAR,Role.MATCH_START,"Начали!",ServerDuelProfile.Match.EXACT));
        f.configure();f.detector.connect("example.org:25566","ExpertX_DA");
        f.say("Начали!");assertTrue(f.alerts.isEmpty());
        f.detector.observe(new DuelEvent(1,1,Source.ACTIONBAR,Change.APPEARED,"Начали!"));assertEquals(1,f.alerts.size());
        f.detector.disconnect();f.detector.observe(new DuelEvent(2,2,Source.ACTIONBAR,Change.APPEARED,"Начали!"));assertEquals(1,f.alerts.size());
    }
    @Test void removalRuleOnlyFiresOnRemoval(){
        var f=new Fixture();f.profile.rules.clear();
        var rule=new ServerDuelProfile.Rule(Source.SCOREBOARD,Role.MATCH_START,"Waiting",ServerDuelProfile.Match.EXACT);rule.change=Change.DISAPPEARED;
        f.profile.rules.add(rule);f.configure();
        f.detector.observe(new DuelEvent(1,1,Source.SCOREBOARD,Change.APPEARED,"Waiting"));assertTrue(f.alerts.isEmpty());
        f.detector.observe(new DuelEvent(2,2,Source.SCOREBOARD,Change.DISAPPEARED,"Waiting"));assertEquals(1,f.alerts.size());
    }
    @Test void playerChatAndInvitesAreNotMatchStarts(){
        var f=new Fixture();
        for(String line:List.of("<Name> Round 1 has started.","[Name -> You] Round 1 has started.","[Name's Party] <Name> Round 1 has started.",
                "[Spectator]<Name> Round 1 has started.","Someone wants to duel you.","Teleported!"))f.say(line);
        assertTrue(f.alerts.isEmpty());
    }
    @Test void domainBoundariesAndPortsAreExplicit(){
        assertEquals(-1,ServerAddressMatcher.score("*.pvplegacy.net","evilpvplegacy.net"));
        assertEquals(-1,ServerAddressMatcher.score("*.pvplegacy.net","pvplegacy.net.evil.com"));
        assertTrue(ServerAddressMatcher.score("pvplegacy.net","PVPLEGACY.NET.:25565")>0);
        assertTrue(ServerAddressMatcher.score("*.pvplegacy.net","play.pvplegacy.net:25565")>0);
        assertEquals(-1,ServerAddressMatcher.score("example.org:25566","example.org:25565"));
        assertTrue(ServerAddressMatcher.score("example.org:25566","example.org:25566")>ServerAddressMatcher.score("*.org","example.org:25566"));
    }
    @Test void unsupportedOrDisabledProfilesCannotFire(){
        var f=new Fixture();f.detector.connect("evilpvplegacy.net","ExpertX_DA");f.say("Round 1 has started.");assertTrue(f.alerts.isEmpty());
        f.profile.enabled=false;f.configure();f.detector.connect("play.pvplegacy.net","ExpertX_DA");f.say("Round 1 has started.");assertTrue(f.alerts.isEmpty());
    }
    @Test void changingNotificationPreferencesDoesNotRearmTheMatch(){
        var f=new Fixture();f.say("Round 1 has started.");
        f.profile.notification.intensity=.4f;f.profile.notification.volume=.25f;f.configure();
        f.say("Round 1 has started.");assertEquals(1,f.alerts.size());
    }
    @Test void templatePlaceholdersAreBoundedAndRegexIsLiteral(){
        assertTrue(new DuelText.Matcher("{self} joined game {number}",true).matches("ExpertX_DA joined game 274","ExpertX_DA",true));
        assertTrue(new DuelText.Matcher("The host{text}the queue",true).matches("The host has left the queue.","",false));
        assertFalse(new DuelText.Matcher("Game (.*)+",false).matches("Game started!","",false));
        assertThrows(IllegalArgumentException.class,()->new DuelText.Matcher("{unknown}",true));
        assertThrows(IllegalArgumentException.class,()->new DuelText.Matcher("{text}{text}",true));
    }
    @Test void suggestionsGeneralizeIdsButPreserveFirstRound(){
        assertEquals("Round 1 has started.",DuelText.suggestedPattern("Round 1 has started.","Expert",Role.MATCH_START));
        assertEquals("Match {number} has started.",DuelText.suggestedPattern("Match 1827 has started.","Expert",Role.MATCH_START));
        assertEquals("Round {number} has started.",DuelText.suggestedPattern("Round 2 has started.","Expert",Role.ROUND_START));
        assertEquals("1",DuelText.suggestedPattern("1","Expert",Role.MATCH_START));
        assertEquals("{self} joined {number}",DuelText.suggestedPattern("Expert123 joined 41","Expert123",Role.QUEUE));
    }
}
