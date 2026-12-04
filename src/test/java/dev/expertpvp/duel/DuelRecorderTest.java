package dev.expertpvp.duel;

import dev.expertpvp.config.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;
import static dev.expertpvp.duel.DuelEvent.*;

class DuelRecorderTest {
    @TempDir Path dir;
    @Test void recordingIsManualAndEveryCountdownValueCanBeLabelled(){
        AtomicLong time=new AtomicLong();var recorder=new DuelRecorder(time::get);
        recorder.observe(Source.TITLE,"3",Change.APPEARED);assertNull(recorder.last());
        recorder.start("example.org","Expert");
        for(int n=3;n>0;n--){recorder.observe(Source.TITLE,""+n,Change.APPEARED);time.addAndGet(1000);}
        recorder.marker();var data=recorder.stop("manual");
        assertEquals(4,data.rows.size());assertEquals("3",data.rows.getFirst().text);
        assertEquals("1",data.rows.get(2).text);assertEquals(2000,data.rows.get(2).millis);
        assertEquals(Role.NONE,data.rows.getFirst().role);assertEquals(Role.COUNTDOWN,data.rows.getFirst().suggestion);
        assertTrue(data.selectedRules().isEmpty(),"Suggestions are not an implicit approval");
    }
    @Test void playerPrivateMessagesAreExcluded(){
        var r=new DuelRecorder();r.start("example.org","Expert");
        r.observe(Source.SYSTEM,"[Someone -> You] secret",Change.APPEARED);
        r.observe(Source.SYSTEM,"<Someone> hello",Change.APPEARED);
        assertTrue(r.current().rows.isEmpty());
    }
    @Test void recordingStopsAtABoundedLimit(){
        AtomicLong time=new AtomicLong();var r=new DuelRecorder(time::get);r.start("example.org","Expert");
        for(int i=0;i<3000;i++){time.addAndGet(1000);r.observe(Source.SYSTEM,"Event "+i,Change.APPEARED);}
        assertFalse(r.active());assertNotNull(r.last());assertTrue(r.last().rows.size()<=DuelRecording.LIMIT);
    }
    @Test void literalRowsDoNotBecomeUnsafeTemplates(){
        var r=new DuelRecorder();r.start("example.org","Expert");
        r.observe(Source.SYSTEM,"{prefix} Something started!",Change.APPEARED);
        var row=r.current().rows.getFirst();assertEquals(ServerDuelProfile.Match.EXACT,row.match);
        row.role=Role.MATCH_START;assertDoesNotThrow(()->r.current().selectedRules());
    }
    @Test void escapedTextCannotCreateAnUnreadableOversizeRecording()throws Exception{
        AtomicLong time=new AtomicLong();var recorder=new DuelRecorder(time::get);recorder.start("example.org","Expert");
        for(int i=0;i<2000;i++){time.addAndGet(1000);recorder.observe(Source.TITLE,"<".repeat(256),Change.APPEARED);}
        var data=recorder.last();assertNotNull(data);
        assertTrue(ConfigManager.JSON.toJson(data).getBytes(java.nio.charset.StandardCharsets.UTF_8).length<DuelWorkspace.MAX_RECORD_BYTES);
        try(var w=new DuelWorkspace(dir,new ClientConfig(),s->fail(s))){w.saveRecording(data);}
        try(var w=new DuelWorkspace(dir,new ClientConfig(),s->fail(s))){assertFalse(w.loadRecording(w.recordings().getFirst()).rows.isEmpty());}
    }
    @Test void workspaceRoundTripBackupAndSeparateHudConfig()throws Exception{
        ClientConfig hud=new ClientConfig();hud.widgets.get("health").scale=.91f;
        try(var w=new DuelWorkspace(dir,hud,s->fail(s))){
            var c=DuelWorkspace.copy(w.config());c.servers.getFirst().notification.rounds=true;w.apply(c);
            assertEquals(.91f,hud.widgets.get("health").scale);
            var r=new DuelRecorder();r.start("example.org","Expert");r.observe(Source.TITLE,"Fight!",Change.APPEARED);
            var data=r.stop("manual");data.rows.getFirst().role=Role.MATCH_START;
            w.saveRecording(data);w.exportProfile(c.servers.getFirst());
        }
        try(var w=new DuelWorkspace(dir,new ClientConfig(),s->fail(s))){
            assertTrue(w.config().servers.getFirst().notification.rounds);
            assertEquals(1,w.recordings().size());assertEquals(Role.MATCH_START,w.loadRecording(w.recordings().getFirst()).rows.getFirst().role);
            assertTrue(Files.list(dir.resolve("backups")).findAny().isPresent());
            assertEquals(1,w.importProfiles(dir.resolve("exports/duel-pvplegacy.json")).size());
        }
    }
    @Test void futureServerProfilesArePreserved()throws Exception{
        String future="{\"schemaVersion\":999,\"servers\":[]}";Files.writeString(dir.resolve("duel-servers.json"),future);
        try(var w=new DuelWorkspace(dir,new ClientConfig(),s->{})){
            assertThrows(java.io.IOException.class,()->w.apply(DuelProfiles.defaults(new ClientConfig())));
        }
        assertEquals(future,Files.readString(dir.resolve("duel-servers.json")));
    }
    @Test void replayUsesLabelsWithoutPerformingActualActions(){
        var recorder=new DuelRecorder();recorder.start("example.org","Expert");
        recorder.observe(Source.TITLE,"Fight!",Change.APPEARED);var data=recorder.stop("manual");
        data.rows.getFirst().role=Role.MATCH_START;
        var p=new ServerDuelProfile();p.name="Example";p.addresses.add("example.org");
        var result=DuelReplay.run(p,data);
        assertEquals(1,result.matches());assertEquals(Set.of(data.rows.getFirst().id),result.triggers());
        assertTrue(p.rules.isEmpty(),"Preview must not alter the real profile");
    }
    @Test void oldUntouchedBuiltinMigratesWithBackupAndPreservesSoundPreferences()throws Exception{
        var old=DuelProfiles.defaults(new ClientConfig());var p=old.servers.getFirst();
        p.rules.removeIf(r->r.role==Role.MATCH_ACCEPTED||r.pattern.equals("Welcome back to the lobby."));p.builtinRevision=0;
        p.notification.notifyAt=ServerDuelProfile.NotifyAt.START;p.notification.volume=.35f;p.notification.tone=ClientConfig.Sound.BELL;
        Files.writeString(dir.resolve("duel-servers.json"),ConfigManager.JSON.toJson(old));
        try(var w=new DuelWorkspace(dir,new ClientConfig(),s->fail(s))){
            var migrated=w.config().servers.getFirst();assertEquals(ServerDuelProfile.NotifyAt.ACCEPTED,migrated.notification.notifyAt);
            assertEquals(.35f,migrated.notification.volume);assertEquals(ClientConfig.Sound.BELL,migrated.notification.tone);
            assertTrue(migrated.rules.stream().anyMatch(r->r.role==Role.MATCH_ACCEPTED));
            try(var backups=Files.list(dir.resolve("backups"))){assertEquals(1,backups.count());}
        }
    }
    @Test void userModifiedBuiltinKeepsPatternsWhenLobbyRuleAdded(){
        var data=DuelProfiles.defaults(new ClientConfig());var p=data.servers.getFirst();
        p.rules.removeIf(r->r.role==Role.MATCH_ACCEPTED||r.pattern.equals("Welcome back to the lobby."));p.builtinRevision=0;p.rules.getFirst().pattern="My queue text";
        p.notification.notifyAt=ServerDuelProfile.NotifyAt.START;
        assertTrue(data.upgradeBuiltins(new ClientConfig()));assertEquals("My queue text",p.rules.getFirst().pattern);
        assertEquals(ServerDuelProfile.NotifyAt.START,p.notification.notifyAt);
    }
    @Test void previousEarlyBuiltinGainsExplicitNewMatchBoundaryWithoutReplacingRules(){
        var data=DuelProfiles.defaults(new ClientConfig());var p=data.servers.getFirst();p.reviewed=true;p.builtinRevision=1;
        var primary=p.rules.stream().filter(r->r.role==Role.MATCH_ACCEPTED&&r.pattern.contains("/leave")).findFirst().orElseThrow();
        primary.startsNewMatch=false;var original=p.rules;p.notification.volume=.23f;
        assertTrue(data.upgradeBuiltins(new ClientConfig()));assertSame(original,p.rules);
        assertTrue(primary.startsNewMatch);assertEquals(.23f,p.notification.volume);assertTrue(p.reviewed);
    }
    @Test void preparationSuggestionAndReplayUseAcceptedRole(){
        var recorder=new DuelRecorder();recorder.start("example.org","Expert");
        recorder.observe(Source.SYSTEM,"Game is starting in 3 seconds.",Change.APPEARED);var data=recorder.stop("manual");
        assertEquals(Role.MATCH_ACCEPTED,data.rows.getFirst().suggestion);data.rows.getFirst().role=Role.MATCH_ACCEPTED;
        var p=new ServerDuelProfile();p.addresses.add("example.org");
        var result=DuelReplay.run(p,data);assertEquals(1,result.matches());assertEquals(0,result.rounds());
    }
}
