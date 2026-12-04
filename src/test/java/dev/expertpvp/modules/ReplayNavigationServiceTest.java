package dev.expertpvp.modules;

import dev.expertpvp.replay.capture.*;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.timeline.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

final class ReplayNavigationServiceTest {
    @TempDir Path directory;
    private record Recorded(UUID recording,UUID match,TrackRef track,TimelineStamp moved){}
    private Recorded record()throws Exception{
        UUID recording=UUID.randomUUID(),match=UUID.randomUUID();AtomicLong nanos=new AtomicLong();MatchTimeline timeline=new MatchTimeline(nanos::get);TrackRef track=new TrackRef(1,0);TimelineStamp moved;
        var meta=new Meta("{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}");
        try(var capture=new CaptureCoordinator(CaptureSettings.DEFAULT,nanos::get,FrameSink.JOURNAL,null,timeline)){
            capture.start(new StartRequest(directory.resolve(recording+".eprj"),new Header(recording,0,774,1),meta,new EpochSpec("minecraft:overworld",0,64,0,Reason.MANUAL,1L))).get(5,TimeUnit.SECONDS);
            capture.beginTick(1);int type=capture.entityType("minecraft:player","expertpvp:player",1,63);
            assertTrue(capture.emit(new EntitySpawn(track,type,1,123,UUID.randomUUID(),fields(0))));
            nanos.set(2_000_000);moved=timeline.next(1);assertTrue(capture.emitStamped(moved,new EntitySample(track,fields(4096))));capture.endTick();
            assertEquals(CaptureStatus.READY,capture.finish(Reason.MANUAL).get(5,TimeUnit.SECONDS).status());
        }
        return new Recorded(recording,match,track,moved);
    }
    private static EntityFields fields(int x){return new EntityFields(new Position(x,0,0),new Rotation(0,0),new BodyHead(0,0),null,Pose.STANDING,null,null,null,0L,null,0L);}
    private static KeyMomentNavigation.Target target(Recorded file){return new KeyMomentNavigation.Target(KeyMomentNavigation.Action.SEEK,KeyMomentNavigation.Reason.NONE,file.match(),UUID.randomUUID(),file.recording(),file.recording()+".eprj",file.moved().timeUs(),file.moved().eventSeq(),false);}
    private static void retired(ReplayNavigationService service,ByteBudget budget)throws Exception{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);while(service.diagnostics().activeSelections()!=0&&System.nanoTime()<deadline)Thread.sleep(1);
        assertEquals(0,service.diagnostics().activeSelections());assertEquals(0,budget.used());
    }
    @Test void detailsOnlyDoesNotCreateDirectoryWorkerOrReader(){
        Path absent=directory.resolve("absent");ByteBudget budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
        try(var service=new ReplayNavigationService(absent,budget)){
            var details=new KeyMomentNavigation.Target(KeyMomentNavigation.Action.DETAILS,KeyMomentNavigation.Reason.NO_MANIFEST,UUID.randomUUID(),UUID.randomUUID(),null,null,0,null,false);
            assertThrows(ExecutionException.class,()->service.seek(details).get(5,TimeUnit.SECONDS));assertFalse(service.diagnostics().workerStarted());assertFalse(Files.exists(absent));assertEquals(0,budget.used());
        }
    }
    @Test void actualSeekRetainsSnapshotPagesAndDictionariesUntilExplicitReleaseAndEnforcesTwoSelectionCap()throws Exception{
        Recorded file=record();ByteBudget budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
        try(var service=new ReplayNavigationService(directory,budget)){
            var first=service.seek(target(file)).get(5,TimeUnit.SECONDS);var second=service.seek(target(file)).get(5,TimeUnit.SECONDS);
            assertEquals(file.moved().timeUs(),first.scene().stamp().timeUs());assertEquals(4096,first.scene().entities().get(file.track()).fields().position().xQ());
            assertEquals("minecraft:player",first.types().values().iterator().next().typeKey());assertTrue(budget.used()>=32L*1024*1024);
            assertThrows(ExecutionException.class,()->service.seek(target(file)).get(5,TimeUnit.SECONDS));
            first.close();second.close();retired(service,budget);assertThrows(IllegalStateException.class,first::scene);
        }
    }
    @Test void wrongRecordingHeaderIsRejectedWithoutLeakingReaderBudget()throws Exception{
        Recorded file=record();UUID wrong=UUID.randomUUID();Files.copy(directory.resolve(file.recording()+".eprj"),directory.resolve(wrong+".eprj"));
        ByteBudget budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
        try(var service=new ReplayNavigationService(directory,budget)){
            var target=new KeyMomentNavigation.Target(KeyMomentNavigation.Action.SEEK,KeyMomentNavigation.Reason.NONE,file.match(),UUID.randomUUID(),wrong,wrong+".eprj",file.moved().timeUs(),null,false);
            ExecutionException failure=assertThrows(ExecutionException.class,()->service.seek(target).get(5,TimeUnit.SECONDS));assertTrue(failure.getCause().getMessage().contains("RECORDING_ID_MISMATCH"));assertEquals(0,budget.used());
        }
    }
}
