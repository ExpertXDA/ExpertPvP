package dev.expertpvp.modules;

import dev.expertpvp.analytics.AnalyticsModel;
import dev.expertpvp.duel.lifecycle.*;
import dev.expertpvp.replay.capture.*;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class RecordingAdmissionTest {
    @TempDir Path root;
    private static final Meta META=new Meta("{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}");
    private final class Fixture implements AutoCloseable {
        final UUID self=UUID.randomUUID();final MatchLifecycleService lifecycle=new MatchLifecycleService();
        final CompletableFuture<RecordingStorage.Permit> permission=new CompletableFuture<>();
        final AtomicInteger drivers=new AtomicInteger(),writers=new AtomicInteger(),unused=new AtomicInteger(),published=new AtomicInteger();
        final AtomicReference<RecordingStorage.Request> request=new AtomicReference<>();final AtomicReference<CaptureSettings> capturedPolicy=new AtomicReference<>();
        final MatchModuleCoordinator modules;final ReplayRecordingController recorder;
        Fixture(){
            lifecycle.connect("qa.invalid",self,"Owner");var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
            recorder=new ReplayRecordingController(root.resolve("replays/temp"),(capture,policy,participants)->{
                drivers.incrementAndGet();capturedPolicy.set(policy);
                return new ReplayRecordingController.Driver(){public void start(){}public void tick(){}public Optional<TrackRef> capturedTrack(UUID id){return Optional.empty();}public void setParticipants(Set<UUID> ids){}public void close(){}};
            },(start,policy,shared)->{writers.incrementAndGet();return FrameSink.JOURNAL.open(start,policy,shared);},budget);
            var settings=new ModuleSettings();settings.analyticsEnabled=true;settings.recordingEnabled=true;settings.matchQuotaBytes=1024*1024;
            modules=new MatchModuleCoordinator(lifecycle,settings,new MatchModuleCoordinator.Environment(){
                public UUID selfId(){return self;}public boolean captureAvailable(){return true;}
                public EpochSpec epoch(Reason reason,Long round){return new EpochSpec("minecraft:overworld",0,64,0,reason,round);}public Meta metadata(UUID id){return META;}
            },consumer->new MatchModuleCoordinator.Observer(){public void start(){consumer.accept(new AnalyticsModel.RawObservation(new AnalyticsModel.SelfHealth(20,20,0),AnalyticsModel.Quality.OBSERVED,AnalyticsModel.Provenance.CLIENT_OBSERVED,"qa.self"));}public void tick(){}public void requestOwnSnapshot(){}public long ownHealthReads(){return 1;}public void close(){}},
                recorder,new MatchSummaryStore(root.resolve("combat")),budget,message->{},input->{request.set(input);return permission;});
            modules.beginTick(0);lifecycle.manualStart();
        }
        RecordingStorage.Permit grant(){var input=request.get();assertNotNull(input);return grant(input.quotaBytes());}
        RecordingStorage.Permit grant(long quota){var input=request.get();assertNotNull(input);return new RecordingStorage.Permit(){
            public UUID recordingId(){return input.recordingId();}public long quotaBytes(){return quota;}public void unused(){unused.incrementAndGet();}
            public CompletableFuture<Void> publish(ReplayRecordingController.ClosedSegment result,MatchManifest manifest){published.incrementAndGet();assertEquals(input.recordingId(),result.context().recordingId());return CompletableFuture.completedFuture(null);}
        };}
        void drain()throws Exception {long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);while(System.nanoTime()<deadline){modules.poll();if(!recorder.busy()&&modules.diagnostics().summariesPending()==0&&modules.diagnostics().segmentsPending()==0)return;Thread.sleep(1);}fail("Admission fixture did not settle");}
        public void close(){modules.close();}
    }
    @Test void samplerAndWriterWaitForDiskAdmissionWhileAnalyticsContinuesAndPolicyIsFrozen()throws Exception {
        try(var fixture=new Fixture()){
            assertTrue(fixture.modules.diagnostics().analytics());assertEquals(0,fixture.drivers.get());assertEquals(0,fixture.writers.get());assertFalse(Files.exists(root.resolve("replays")));
            var changed=new ModuleSettings();changed.analyticsEnabled=true;changed.recordingEnabled=true;changed.matchQuotaBytes=2L*1024*1024*1024;fixture.modules.applySettings(changed);
            fixture.permission.complete(fixture.grant());fixture.modules.beginTick(1);fixture.modules.endTick();
            assertEquals(1,fixture.drivers.get());assertEquals(1024*1024,fixture.capturedPolicy.get().storageLimits().maxFileBytes());
            fixture.lifecycle.manualFinish(LifecycleEvent.Outcome.UNKNOWN);fixture.drain();assertEquals(1,fixture.published.get());assertTrue(fixture.modules.lastSummary().isPresent());
        }
    }
    @Test void quotaDenialDoesNotStartSamplingOrStopIndependentAnalytics()throws Exception {
        try(var fixture=new Fixture()){
            fixture.permission.completeExceptionally(new IOException("QUOTA_REACHED"));fixture.modules.beginTick(1);fixture.modules.endTick();
            assertEquals(0,fixture.drivers.get());assertEquals(0,fixture.writers.get());assertTrue(fixture.modules.diagnostics().analytics());
            fixture.lifecycle.manualFinish(LifecycleEvent.Outcome.UNKNOWN);fixture.drain();assertTrue(fixture.modules.lastSummary().isPresent());assertFalse(Files.exists(root.resolve("replays")));
        }
    }
    @Test void remainingLogicalQuotaBecomesPhysicalSegmentLimit()throws Exception {
        try(var fixture=new Fixture()){
            fixture.permission.complete(fixture.grant(256*1024));fixture.modules.beginTick(1);fixture.modules.endTick();
            assertEquals(256*1024,fixture.capturedPolicy.get().storageLimits().maxFileBytes());
            fixture.lifecycle.manualFinish(LifecycleEvent.Outcome.UNKNOWN);fixture.drain();assertEquals(1,fixture.published.get());
        }
    }
    @Test void lateAdmissionAfterMatchEndRetiresWithoutNativeCallsEvenOnStorageThread()throws Exception {
        try(var fixture=new Fixture()){
            fixture.lifecycle.manualFinish(LifecycleEvent.Outcome.UNKNOWN);
            Thread storage=new Thread(()->fixture.permission.complete(fixture.grant()),"QA late admission");storage.start();storage.join(5000);assertFalse(storage.isAlive());
            fixture.drain();assertEquals(1,fixture.unused.get());assertEquals(0,fixture.drivers.get());assertEquals(0,fixture.writers.get());
        }
    }
}
