package dev.expertpvp.modules;

import dev.expertpvp.replay.capture.*;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.replay.storage.fs.ManagedFileAccess;
import dev.expertpvp.replay.storage.library.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Actual guarded journal fixture; this does not claim a native world/capture-driver observation. */
class ManagedMatchUsageTest {
    @TempDir Path root;
    private static final Meta META=new Meta("{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}");
    private static void settle(ReplayStorageService service)throws Exception {long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);while(System.nanoTime()<deadline){var d=service.diagnostics();if(d.active()==0&&d.queued()==0&&d.retirements()==0)return;Thread.sleep(1);}fail("Managed usage did not settle: "+service.diagnostics());}
    @Test void liveLogicalMatchProtectsClosedSegmentsAcrossRotationAndReleasesWithoutMarkingReviewed()throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(ManagedFileAccess.supported());
        var milliseconds=new AtomicLong(1000);var clock=new Clock(){public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId zone){return this;}public Instant instant(){return Instant.ofEpochMilli(milliseconds.get());}public long millis(){return milliseconds.get();}};
        var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());Path directory=root.resolve("replays");
        var service=new ReplayStorageService(directory,budget,clock,new ManagedFileAccess(directory),new StorageLeaseRegistry());
        var policy=new ReplayRetention.Policy(ModuleSettings.Retention.KEEP_TEMP,1,20,2L*1024*1024*1024);service.configureRetention(policy);
        var bridge=new ManagedRecordingStorage(service);UUID source=UUID.randomUUID(),recording=UUID.randomUUID();Path journal=directory.resolve("temp").resolve(recording+".eprj");
        try{
            var admission=bridge.admit(new RecordingStorage.Request(recording,source,1024*1024)).get(8,TimeUnit.SECONDS);
            var epoch=new EpochBegin(1,"minecraft:overworld",0,64,0,Reason.MANUAL,null);
            var boundary=new MatchRoundEvent(MatchSignal.MATCH_START,source,null,1L,"qa",1,"qa.fixture",SignalSource.SYSTEM,1,List.of(),Outcome.UNKNOWN,Reason.MANUAL);
            var settings=CaptureSettings.DEFAULT;EprjJournalWriter.CommitResult committed;
            try(var sink=bridge.frameFactory().open(new StartRequest(journal,new Header(recording,1000,774,1),META,new EpochSpec("minecraft:overworld",0,64,0,Reason.MANUAL,null)),settings,budget)){
                sink.append(new Frame(0,0,FrameType.META,true,META));sink.append(new Frame(1,1,FrameType.EPOCH_BEGIN,true,new EventBatch(FrameType.EPOCH_BEGIN,List.of(new TimedEvent(new Stamp(1,1,1),epoch)))));
                sink.append(new Frame(2,2,FrameType.MATCH_ROUND_EVENTS,true,new EventBatch(FrameType.MATCH_ROUND_EVENTS,List.of(new TimedEvent(new Stamp(2,2,1),boundary)))));committed=sink.commit(Reason.MANUAL);
            }
            var context=new ReplayRecordingController.Context(source,recording,META,new EpochSpec("minecraft:overworld",0,64,0,Reason.MANUAL,null),false,"QA guarded journal fixture");
            var segment=new ReplayRecordingController.ClosedSegment(context,new CaptureResult(CaptureStatus.READY,committed.journal(),null,committed.manifest(),"QA guarded journal fixture",CaptureTelemetry.DISABLED),1,2,1,2,false,"");
            var grouping=new MatchManifest(source,1,"RECORDED",List.of(),List.of(new MatchManifest.SegmentRef(recording,source,recording+".eprj",1,2,1,2,false,"")),false,"");
            admission.publish(segment,grouping).get(8,TimeUnit.SECONDS);settle(service);assertTrue(Files.isRegularFile(journal));
            milliseconds.addAndGet(2*86_400_000L);service.cleanup(policy).get(8,TimeUnit.SECONDS);assertTrue(Files.isRegularFile(journal),"Live match lost a previous segment between writers");
            try(var view=service.getView(source).get(8,TimeUnit.SECONDS)){assertFalse(view.value().reviewed(),"Internal usage was mistaken for a genuine review dismissal");}
            bridge.matchEnded(source);settle(service);service.cleanup(policy).get(8,TimeUnit.SECONDS);settle(service);assertFalse(Files.exists(journal));
            var retired=assertThrows(ExecutionException.class,()->service.getView(source).get(8,TimeUnit.SECONDS));
            assertEquals(StorageModel.Code.NOT_FOUND,assertInstanceOf(ReplayStorageService.StorageException.class,retired.getCause()).code());
        }finally{bridge.matchEnded(source);bridge.close();settle(service);service.close();}
        assertEquals(0,budget.used());
    }
}
