package dev.expertpvp.replay.storage.library;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StorageWorkerTest {
    private static void await(CountDownLatch latch)throws InterruptedException { assertTrue(latch.await(5,TimeUnit.SECONDS)); }
    @Test void constructionAndCloseWithoutUseStartNoWorker() {
        var worker=new StorageWorker();assertFalse(worker.diagnostics().started());worker.close();
        assertFalse(worker.diagnostics().started());assertTrue(worker.submit(()->1).isCompletedExceptionally());
    }
    @Test void retirementRemainsAdmittedWhenTwoUiJobsAreQueued()throws Exception {
        var worker=new StorageWorker();var running=new CountDownLatch(1);var finish=new CountDownLatch(1);
        AtomicInteger order=new AtomicInteger();
        var first=worker.submit(()->{worker.leaseAcquired();running.countDown();await(finish);return 1;});await(running);
        var second=worker.submit(()->{assertEquals(1,order.get());return 2;});var third=worker.submit(()->3);
        assertTrue(worker.submit(()->4).isCompletedExceptionally());
        var retired=new CountDownLatch(1);worker.retire(()->{order.incrementAndGet();worker.leaseReleased();retired.countDown();});
        finish.countDown();assertEquals(1,first.get(5,TimeUnit.SECONDS));await(retired);
        assertEquals(2,second.get(5,TimeUnit.SECONDS));assertEquals(3,third.get(5,TimeUnit.SECONDS));worker.close();
    }
    @Test void shutdownDeniesQueuedActionsButStillReleasesOutstandingPermit()throws Exception {
        var worker=new StorageWorker();var running=new CountDownLatch(1);var finish=new CountDownLatch(1);
        var first=worker.submit(()->{worker.leaseAcquired();running.countDown();await(finish);return 1;});await(running);
        AtomicInteger writes=new AtomicInteger();var queued=worker.submit(writes::incrementAndGet);worker.close();
        var released=new CountDownLatch(1);worker.retire(()->{worker.leaseReleased();released.countDown();});finish.countDown();
        assertEquals(1,first.get(5,TimeUnit.SECONDS));await(released);assertThrows(ExecutionException.class,()->queued.get(5,TimeUnit.SECONDS));
        assertEquals(0,writes.get());assertEquals(0,worker.diagnostics().leases());
    }
}
