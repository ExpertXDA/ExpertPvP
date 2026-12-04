package dev.expertpvp.modules;

import dev.expertpvp.analytics.AnalyticsModel;
import dev.expertpvp.duel.*;
import dev.expertpvp.duel.lifecycle.*;
import dev.expertpvp.replay.capture.*;
import dev.expertpvp.replay.model.EprjModel;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.timeline.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

/** Composition tests use the real journal/summary workers and pure deterministic observation/driver fixtures. */
final class MatchModuleCoordinatorTest {
    @TempDir Path directory;
    private static final EprjModel.Meta META=new EprjModel.Meta("{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}");
    private static final class Fixture implements AutoCloseable {
        final Thread owner=Thread.currentThread();final UUID self=UUID.randomUUID();final AtomicLong nanos=new AtomicLong();
        final ByteBudget budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
        final AtomicInteger driverCreates=new AtomicInteger(),driverTicks=new AtomicInteger(),driverCloses=new AtomicInteger(),writerOpens=new AtomicInteger(),observerCreates=new AtomicInteger(),observerCloses=new AtomicInteger();
        final AtomicBoolean failDriver=new AtomicBoolean(),failObserver=new AtomicBoolean(),failObserverClose=new AtomicBoolean();
        final List<String> errors=new ArrayList<>();final Path root;
        final MatchLifecycleService lifecycle=new MatchLifecycleService(()->new MatchTimeline(nanos::get),nanos::get);
        final ReplayRecordingController recorder;final MatchSummaryStore store;final MatchModuleCoordinator modules;
        long input,tick;
        Fixture(Path root,boolean analytics,boolean recording){
            this.root=root;ServerDuelProfile profile=new ServerDuelProfile();profile.id="own-integration";profile.name="Own integration";profile.addresses.add("qa.invalid");
            rule(profile,DuelEvent.Role.MATCH_ACCEPTED,"ACCEPT",false).startsNewMatch=true;
            rule(profile,DuelEvent.Role.MATCH_START,"START",false);rule(profile,DuelEvent.Role.ROUND_START,"ROUND {number}",true);
            rule(profile,DuelEvent.Role.ROUND_END,"ROUND END",false);rule(profile,DuelEvent.Role.MATCH_END,"END",false);
            DuelProfiles profiles=new DuelProfiles();profiles.servers.add(profile);lifecycle.configure(profiles);lifecycle.connect("qa.invalid",self,"Owner");
            recorder=new ReplayRecordingController(root.resolve("replays/temp"),(capture,settings,participants)->{
                assertSame(owner,Thread.currentThread());driverCreates.incrementAndGet();
                return new ReplayRecordingController.Driver(){
                    EprjModel.TrackRef track;
                    public void start(){
                        int type=capture.entityType("minecraft:player","expertpvp:player",1,63);track=new EprjModel.TrackRef(capture.nextTrackId(),0);
                        EprjModel.EntityFields fields=new EprjModel.EntityFields(new EprjModel.Position(0,0,0),new EprjModel.Rotation(0,0),new EprjModel.BodyHead(0,0),null,EprjModel.Pose.STANDING,null,null,null,0L,null,0L);
                        assertTrue(capture.emit(new EprjModel.EntitySpawn(track,type,capture.context().epochId(),123,self,fields)));
                    }
                    public void tick(){assertSame(owner,Thread.currentThread());driverTicks.incrementAndGet();if(failDriver.getAndSet(false))throw new IllegalStateException("Injected recorder driver failure");}
                    public Optional<EprjModel.TrackRef> capturedTrack(UUID id){return id.equals(self)?Optional.ofNullable(track):Optional.empty();}
                    public void setParticipants(Set<UUID> participants){assertSame(owner,Thread.currentThread());assertTrue(participants.contains(self));}
                    public void close(){assertSame(owner,Thread.currentThread());driverCloses.incrementAndGet();track=null;}
                };
            },(request,settings,shared)->{assertNotSame(owner,Thread.currentThread());writerOpens.incrementAndGet();return FrameSink.JOURNAL.open(request,settings,shared);},budget);
            store=new MatchSummaryStore(root.resolve("combat"));ModuleSettings settings=settings(analytics,recording);
            modules=new MatchModuleCoordinator(lifecycle,settings,new MatchModuleCoordinator.Environment(){
                public UUID selfId(){return self;}public boolean captureAvailable(){return true;}
                public EpochSpec epoch(EprjModel.Reason reason,Long round){return new EpochSpec("minecraft:overworld",0,64,0,reason,round);}
                public EprjModel.Meta metadata(UUID match){return META;}
            },consumer->{
                observerCreates.incrementAndGet();return new MatchModuleCoordinator.Observer(){
                    long reads;boolean active=true;
                    private void health(){reads++;consumer.accept(new AnalyticsModel.RawObservation(new AnalyticsModel.SelfHealth(18,20,0),AnalyticsModel.Quality.OBSERVED,AnalyticsModel.Provenance.CLIENT_OBSERVED,"own.health"));}
                    public void start(){health();}
                    public void tick(){if(failObserver.getAndSet(false)){active=false;throw new IllegalStateException("Injected observer tick failure");}health();}
                    public void requestOwnSnapshot(){/* Native observer also defers the requested snapshot to its next tick. */}
                    public long ownHealthReads(){return reads;}
                    public boolean active(){return active;}
                    public void close(){active=false;observerCloses.incrementAndGet();if(failObserverClose.getAndSet(false))throw new IllegalStateException("Injected observer close failure");}
                };
            },recorder,store,budget,errors::add);
            modules.beginTick(0);
        }
        static ServerDuelProfile.Rule rule(ServerDuelProfile profile,DuelEvent.Role role,String text,boolean template){var rule=new ServerDuelProfile.Rule(DuelEvent.Source.SYSTEM,role,text,template?ServerDuelProfile.Match.TEMPLATE:ServerDuelProfile.Match.EXACT);profile.rules.add(rule);return rule;}
        static ModuleSettings settings(boolean analytics,boolean recording){ModuleSettings settings=new ModuleSettings();settings.analyticsEnabled=analytics;settings.recordingEnabled=recording;return settings;}
        void say(String text){nanos.addAndGet(1_000_000);lifecycle.observe(new DuelEvent(++input,nanos.get()/1_000_000,DuelEvent.Source.SYSTEM,DuelEvent.Change.APPEARED,text));}
        void start(){say("ACCEPT");say("START");}
        void tick(){nanos.addAndGet(50_000_000);modules.beginTick(++tick);modules.endTick();}
        void attack(){nanos.addAndGet(1_000_000);modules.observe(new AnalyticsModel.RawObservation(new AnalyticsModel.AttackAttempt(null,1.0,3.0,AnalyticsModel.DistanceFormula.CENTER_3D,false),AnalyticsModel.Quality.OBSERVED,AnalyticsModel.Provenance.CLIENT_INPUT,"own.attack"));}
        void apply(boolean analytics,boolean recording){modules.applySettings(settings(analytics,recording));}
        void end(){say("ROUND END");say("END");}
        void drain()throws Exception{
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while(System.nanoTime()<deadline){modules.poll();var diagnostics=modules.diagnostics();if(!recorder.busy()&&diagnostics.summariesPending()==0&&diagnostics.segmentsPending()==0)return;Thread.sleep(1);}
            fail("Composition workers did not settle: "+modules.diagnostics()+" / "+recorder.diagnostics());
        }
        List<Path> journals()throws Exception{Path replay=root.resolve("replays/temp");if(!Files.exists(replay))return List.of();try(var files=Files.list(replay)){return files.filter(path->path.toString().endsWith(".eprj")).toList();}}
        public void close(){modules.close();}
    }
    private static List<EprjModel.TimedEvent> events(Path file)throws Exception{
        List<EprjModel.TimedEvent> events=new ArrayList<>();try(EprjJournalReader reader=new EprjJournalReader(file,EprjLimits.DEFAULT)){
            assertEquals(EprjJournalReader.Status.READY,reader.status());for(int i=0;i<reader.frameCount();i++)try(var lease=reader.leaseFrame(i)){if(lease.frame().payload() instanceof EprjModel.EventBatch batch)events.addAll(batch.events());}
        }return events;
    }
    @Test void allFourModesHaveIndependentActualWorkersAndShareTheSameSemanticStamp()throws Exception{
        for(boolean analytics:new boolean[]{false,true})for(boolean recording:new boolean[]{false,true})try(Fixture f=new Fixture(directory.resolve("mode-"+analytics+"-"+recording),analytics,recording)){
            f.start();UUID match=f.lifecycle.snapshot().matchId();f.tick();f.attack();f.tick();f.end();f.drain();
            assertEquals(analytics,f.modules.lastSummary().isPresent(),f.errors.toString());assertEquals(recording?1:0,f.journals().size(),f.errors.toString());
            assertEquals(analytics?1:0,f.modules.diagnostics().collectorsCreated());assertEquals(analytics?1:0,f.modules.diagnostics().metricRuns());
            assertEquals(recording?1:0,f.driverCreates.get());assertEquals(f.driverCreates.get(),f.driverCloses.get());assertEquals(analytics||recording?1:0,f.observerCreates.get());
            if(!analytics&&!recording){assertEquals(0,f.budget.used());assertFalse(Files.exists(f.root));assertTrue(f.modules.manifest(match).isEmpty());}
            if(!analytics)assertFalse(f.store.diagnostics().workerStarted());
            if(analytics&&recording){
                var observed=f.modules.lastSummary().orElseThrow().archive().events().stream().filter(e->e.data() instanceof AnalyticsModel.AttackAttempt).findFirst().orElseThrow();
                var recorded=events(f.journals().getFirst()).stream().filter(e->e.event() instanceof EprjModel.CombatEvent combat&&combat.type()==EprjModel.CombatType.ATTACK_ATTEMPT).findFirst().orElseThrow();
                assertEquals(observed.stamp().eventSeq(),recorded.stamp().eventSeq());assertEquals(observed.stamp().timeUs(),recorded.stamp().timeUs());assertEquals(observed.stamp().clientTickSeq(),recorded.stamp().clientTickSeq());
            }
        }
    }
    @Test void midRoundTogglesPreserveMatchAndOnlyPauseTheirOwnConsumer()throws Exception{
        try(Fixture f=new Fixture(directory.resolve("toggles"),true,true)){
            f.start();UUID match=f.lifecycle.snapshot().matchId();f.tick();f.attack();
            f.apply(false,true);assertFalse(f.modules.diagnostics().analytics());assertTrue(f.recorder.active());f.attack();f.tick();
            f.apply(true,true);f.attack();f.tick();
            f.apply(true,false);assertTrue(f.modules.diagnostics().analytics());assertFalse(f.recorder.active());f.attack();f.drain();
            f.apply(true,true);assertTrue(f.recorder.active());assertEquals(match,f.lifecycle.snapshot().matchId());f.attack();f.tick();f.end();f.drain();
            assertEquals(2,f.journals().size(),f.errors.toString());assertEquals(1,f.modules.diagnostics().collectorsCreated());
            var summary=f.modules.lastSummary().orElseThrow();assertTrue(summary.partial());
            assertEquals(4,summary.archive().events().stream().filter(e->e.data() instanceof AnalyticsModel.AttackAttempt).count(),"The attack while Analytics OFF must not enter its archive");
            assertEquals(2,f.modules.manifest(match).orElseThrow().segments().size());assertTrue(f.modules.manifest(match).orElseThrow().segments().stream().allMatch(MatchManifest.SegmentRef::partial));
        }
    }
    @Test void enablingOnlyAnalyticsLateCreatesNoReplayResourcesAndReportsPartialCoverage()throws Exception{
        try(Fixture f=new Fixture(directory.resolve("late-analysis"),false,false)){
            f.start();f.tick();f.tick();assertEquals(0,f.observerCreates.get());assertEquals(0,f.driverCreates.get());
            f.apply(true,false);f.tick();f.attack();f.tick();f.end();f.drain();assertTrue(f.modules.lastSummary().orElseThrow().partial());
            assertEquals(0,f.driverCreates.get());assertEquals(0,f.writerOpens.get());assertTrue(f.journals().isEmpty());assertFalse(Files.exists(f.root.resolve("replays")));
        }
    }
    @Test void recorderFailureDoesNotStopHealthyAnalyticsOrAutomaticallyRestartTheRecorder()throws Exception{
        try(Fixture f=new Fixture(directory.resolve("recording-fault"),true,true)){
            f.start();f.failDriver.set(true);f.tick();f.drain();assertTrue(f.modules.diagnostics().analytics());assertFalse(f.recorder.active());
            f.attack();for(int i=0;i<3;i++)f.tick();assertEquals(1,f.driverCreates.get());f.end();f.drain();
            assertTrue(f.modules.lastSummary().isPresent());assertTrue(f.modules.lastSummary().orElseThrow().archive().events().stream().anyMatch(e->e.data() instanceof AnalyticsModel.AttackAttempt));assertTrue(f.journals().isEmpty());
        }
    }
    @Test void observerTickAndCloseFailuresAreIsolatedAndDoNotStopWorldRecording()throws Exception{
        try(Fixture f=new Fixture(directory.resolve("observer-fault"),true,true)){
            f.start();UUID match=f.lifecycle.snapshot().matchId();f.failObserver.set(true);f.failObserverClose.set(true);assertDoesNotThrow(f::tick);
            assertTrue(f.recorder.active());assertFalse(f.modules.diagnostics().analytics());assertTrue(f.observerCloses.get()>0);
            f.apply(true,true);f.tick();f.end();f.drain();assertEquals(1,f.journals().size(),f.errors.toString());
            assertTrue(f.modules.lastSummary().orElseThrow().archive().events().stream().anyMatch(e->e.data() instanceof AnalyticsModel.CoverageGap));
            assertTrue(f.modules.manifest(match).orElseThrow().partial(),"A combat observer GAP must survive successful physical commit as logical partial coverage");
        }
    }
    @Test void physicalBoundaryRotationNeverClosesTheLogicalOpenNMatch()throws Exception{
        try(Fixture f=new Fixture(directory.resolve("rotation"),false,true)){
            f.start();UUID match=f.lifecycle.snapshot().matchId();
            for(int round=1;round<=60;round++){
                f.say("ROUND "+round);f.say("ROUND END");f.tick();
                if(!f.recorder.active()&&f.recorder.busy()){f.drain();f.tick();}
                assertTrue(f.lifecycle.snapshot().active());assertEquals(match,f.lifecycle.snapshot().matchId());
            }
            f.say("END");f.drain();assertTrue(f.journals().size()>=2,f.errors.toString());assertEquals(60,f.modules.manifest(match).orElseThrow().rounds().size());
            for(Path journal:f.journals())assertTrue(events(journal).stream().filter(e->e.event() instanceof EprjModel.MatchRoundEvent).count()<=96);
            assertEquals(0,f.modules.diagnostics().collectorsCreated());
        }
    }
    @Test void delayedLobbyEndAtStartOfNextTickCommitsRecordingAndSummary()throws Exception{
        try(Fixture f=new Fixture(directory.resolve("lobby-tick"),true,true)){
            f.lifecycle.configure(DuelProfiles.defaults(new dev.expertpvp.config.ClientConfig()));f.lifecycle.connect("play.pvplegacy.net",f.self,"Owner");
            f.say("Round 1 has started.");for(int i=0;i<10;i++){f.tick();Thread.sleep(2);}
            assertTrue(f.recorder.active(),f.errors.toString());f.say("Owner has won the game!");f.say("Welcome back to the lobby.");
            f.nanos.addAndGet(3_000_000_000L);f.tick();f.drain();
            assertFalse(f.lifecycle.snapshot().active());assertEquals(1,f.journals().size(),f.errors.toString());
            try(var reader=new EprjJournalReader(f.journals().getFirst(),EprjLimits.DEFAULT)){assertEquals(EprjJournalReader.Status.READY,reader.status());}
            assertEquals(AnalyticsModel.Outcome.WIN,f.modules.lastSummary().orElseThrow().outcome());assertTrue(f.errors.isEmpty(),f.errors.toString());
        }
    }
}
