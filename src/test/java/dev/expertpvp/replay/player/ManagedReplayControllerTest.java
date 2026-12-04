package dev.expertpvp.replay.player;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.replay.storage.fs.ManagedFileAccess;
import dev.expertpvp.replay.storage.library.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

/** Actual Windows storage READ permits and player reader workers; no renderer or fake closed futures. */
class ManagedReplayControllerTest {
    private static Path fixture()throws Exception {org.junit.jupiter.api.Assumptions.assumeTrue(ManagedFileAccess.supported());return Files.createTempDirectory("expertpvp-p5-player-permit-");}
    private static void await(BooleanSupplier condition)throws Exception {long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);while(!condition.getAsBoolean()){if(System.nanoTime()>until)throw new AssertionError("Managed lifetime timed out");Thread.sleep(2);}}
    private static ReplayStorageService.ReadPermit ready(ReplayStorageService storage,ByteBudget budget)throws Exception {
        UUID id=UUID.randomUUID();var write=storage.beginWrite(id,UUID.randomUUID(),1024*1024).get(8,TimeUnit.SECONDS);
        try(var writer=new EprjJournalWriter(write.path(),new Header(id,0,774,1),EprjLimits.DEFAULT,EprjJournalWriter.FaultInjector.NONE,budget,write.createJournalIo())){ManagedReplaySourceTest.append(writer);writer.commit(Reason.MANUAL);}
        storage.publishWrite(write,new ReplayStorageService.ClosedSegment(Reason.MANUAL)).get(8,TimeUnit.SECONDS);write.close();write.closedFuture().get(8,TimeUnit.SECONDS);return storage.acquireRead(id).get(8,TimeUnit.SECONDS);
    }
    private static ReplayFileSource.Selection selection(ReplayPlayerController controller)throws Exception {
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);while(System.nanoTime()<until){var value=controller.poll();if(value.isPresent())return value.orElseThrow();if(controller.diagnostics().state()==ReplayPlayerController.State.ERROR)throw new AssertionError(controller.diagnostics().error());Thread.sleep(2);}throw new AssertionError("Managed selection timed out");
    }
    @Test @Timeout(25) void readPermitOutlivesControllerCloseAndConsumerSelectionUntilActualReaderRetires()throws Exception {
        Path root=fixture();var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());var storage=new ReplayStorageService(root,budget);var controller=new ReplayPlayerController(budget);ReplayFileSource.Selection held=null;
        try{
            var permit=ready(storage,budget);controller.open(permit,null);held=selection(controller);assertEquals(1,controller.managedReadPermits());assertFalse(controller.info().orElseThrow().recoveredPartial());
            controller.close();assertFalse(controller.resourcesReleased());assertFalse(permit.confirmedClosed());assertFalse(permit.closedFuture().isDone());
            assertThrows(java.io.IOException.class,()->Files.move(permit.path(),root.resolve("forbidden-while-held")));
            held.close();held=null;permit.closedFuture().get(8,TimeUnit.SECONDS);await(controller::resourcesReleased);assertTrue(permit.confirmedClosed());assertEquals(0,controller.managedReadPermits());await(()->budget.used()==0);
        }finally{if(held!=null)held.close();controller.close();storage.close();}
    }
    @Test @Timeout(25) void cancelledBeforeReaderOpenClosesUnusedActualPermitAndStartsNoSource()throws Exception {
        Path root=fixture();var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());var storage=new ReplayStorageService(root,budget);var reached=new CountDownLatch(1);var release=new CountDownLatch(1);
        var controller=new ReplayPlayerController(budget,(phase,cancelled)->{if(phase==ReplayPlayerController.IoPhase.BEFORE_OPEN){reached.countDown();if(!release.await(8,TimeUnit.SECONDS))throw new AssertionError("Own open barrier timed out");}});
        try{
            var permit=ready(storage,budget);controller.open(permit,null);assertTrue(reached.await(8,TimeUnit.SECONDS));controller.close();assertFalse(controller.resourcesReleased());assertEquals(0,controller.diagnostics().openSources());release.countDown();permit.closedFuture().get(8,TimeUnit.SECONDS);await(controller::resourcesReleased);assertEquals(0,controller.diagnostics().openSources());assertEquals(0,controller.managedReadPermits());assertTrue(permit.confirmedClosed());await(()->budget.used()==0);
        }finally{release.countDown();controller.close();storage.close();}
    }
    @Test @Timeout(25) void supersededQueuedManagedOpenRetiresItsUnusedPermitWithoutReadingIt()throws Exception {
        Path root=fixture();var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());var storage=new ReplayStorageService(root,budget);var reached=new CountDownLatch(1);var release=new CountDownLatch(1);var firstBarrier=new java.util.concurrent.atomic.AtomicBoolean();
        var controller=new ReplayPlayerController(budget,(phase,cancelled)->{if(phase==ReplayPlayerController.IoPhase.BEFORE_OPEN&&firstBarrier.compareAndSet(false,true)){reached.countDown();if(!release.await(8,TimeUnit.SECONDS))throw new AssertionError("Own superseded barrier timed out");}});ReplayFileSource.Selection held=null;
        try{
            var first=ready(storage,budget);var superseded=ready(storage,budget);var last=ready(storage,budget);controller.open(first,null);assertTrue(reached.await(8,TimeUnit.SECONDS));
            controller.open(superseded,null);controller.open(last,null);superseded.closedFuture().get(8,TimeUnit.SECONDS);assertTrue(superseded.confirmedClosed());assertEquals(0,controller.diagnostics().openSources());
            release.countDown();held=selection(controller);assertEquals(last.recordingId(),controller.info().orElseThrow().header().recordingId());first.closedFuture().get(8,TimeUnit.SECONDS);assertTrue(first.confirmedClosed());assertFalse(last.confirmedClosed());
            controller.close();held.close();held=null;last.closedFuture().get(8,TimeUnit.SECONDS);await(controller::resourcesReleased);assertEquals(0,controller.managedReadPermits());await(()->budget.used()==0);
        }finally{release.countDown();if(held!=null)held.close();controller.close();storage.close();}
    }
}
