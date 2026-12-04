package dev.expertpvp.replay.capture;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

final class CoordinatorInvariantsTest {
    @TempDir Path directory;
    private StartRequest request(String name){return new StartRequest(directory.resolve(name+".eprj"),new Header(UUID.randomUUID(),0,774,1),new Meta("{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}"),new EpochSpec("minecraft:overworld",0,64,0,Reason.MANUAL,1L));}
    @Test void repeatedClientTickCannotResetAndBypassTheCellCap()throws Exception{
        CaptureSettings settings=CaptureSettings.DEFAULT.withCellsPerTick(64);ByteBudget budget=new ByteBudget(settings.storageLimits().managedBytes());
        try(var coordinator=new CaptureCoordinator(settings,()->0L,FrameSink.JOURNAL,budget)){
            coordinator.start(request("repeated_tick")).get(5,TimeUnit.SECONDS);int stone=coordinator.blockState("minecraft:stone",Map.of());AtomicInteger reads=new AtomicInteger();Thread owner=Thread.currentThread();
            SectionSource source=new SectionSource(){public int readCell(SectionRef ref,int index){assertSame(owner,Thread.currentThread());reads.incrementAndGet();return stone;}public boolean current(SectionRef ref){return true;}public CaptureAux snapshotAux(SectionRef ref){assertSame(owner,Thread.currentThread());return CaptureAux.UNKNOWN;}};
            coordinator.beginTick(0);coordinator.acquireSection(new SectionPos(0,4,0),source);coordinator.endTick();assertEquals(64,reads.get());
            coordinator.beginTick(0);coordinator.endTick();coordinator.beginTick(1);coordinator.endTick();
            CaptureResult result=coordinator.completion().get(5,TimeUnit.SECONDS);assertEquals(CaptureStatus.INCOMPLETE,result.status());assertTrue(result.reason().contains("CLIENT_TICK_BRACKET"));assertEquals(64,reads.get());assertEquals(0,budget.used());assertEquals(0,result.telemetry().queueOwnedBytes());
        }
    }
    @Test void nestedClientTickAbortsBeforeASecondCaptureLoopCanRun()throws Exception{
        ByteBudget budget=new ByteBudget(CaptureSettings.DEFAULT.storageLimits().managedBytes());
        try(var coordinator=new CaptureCoordinator(CaptureSettings.DEFAULT,()->0L,FrameSink.JOURNAL,budget)){
            coordinator.start(request("nested_tick")).get(5,TimeUnit.SECONDS);coordinator.beginTick(1);coordinator.beginTick(2);coordinator.endTick();
            CaptureResult result=coordinator.completion().get(5,TimeUnit.SECONDS);assertEquals(CaptureStatus.INCOMPLETE,result.status());assertEquals(0,result.telemetry().totalCellsCopied());assertEquals(0,budget.used());
        }
    }
    @Test void vanillaTimeBetweenTickBracketsDoesNotSpendCaptureWorkBudget()throws Exception{
        AtomicLong nanos=new AtomicLong();AtomicInteger reads=new AtomicInteger();
        try(var coordinator=new CaptureCoordinator(CaptureSettings.DEFAULT.withCellsPerTick(64),nanos::get)){
            coordinator.start(request("vanilla_interval")).get(5,TimeUnit.SECONDS);int state=coordinator.blockState("minecraft:stone",Map.of());
            SectionSource source=new SectionSource(){public int readCell(SectionRef ref,int index){reads.incrementAndGet();return state;}public boolean current(SectionRef ref){return true;}public CaptureAux snapshotAux(SectionRef ref){return CaptureAux.UNKNOWN;}};
            coordinator.beginTick(0);coordinator.acquireSection(new SectionPos(0,4,0),source);
            nanos.addAndGet(50_000_000); // The real game may spend a whole vanilla tick between START and END.
            coordinator.endTick();assertEquals(64,reads.get());assertEquals(0,coordinator.telemetry().lastTickNanos());
            assertEquals(CaptureStatus.READY,coordinator.finish(Reason.MANUAL).get(5,TimeUnit.SECONDS).status());
        }
    }
    @Test void adapterAndBaselineUseTheSameMeasuredWorkSlice()throws Exception{
        AtomicLong nanos=new AtomicLong();AtomicInteger reads=new AtomicInteger();
        try(var coordinator=new CaptureCoordinator(CaptureSettings.DEFAULT.withCellsPerTick(64),nanos::get)){
            coordinator.start(request("shared_work_slice")).get(5,TimeUnit.SECONDS);int state=coordinator.blockState("minecraft:stone",Map.of());
            SectionSource source=new SectionSource(){public int readCell(SectionRef ref,int index){reads.incrementAndGet();return state;}public boolean current(SectionRef ref){return true;}public CaptureAux snapshotAux(SectionRef ref){return CaptureAux.UNKNOWN;}};
            coordinator.beginTick(0);coordinator.acquireSection(new SectionPos(0,4,0),source);coordinator.runCaptureWork(()->nanos.addAndGet(750_000));
            coordinator.endTick();assertEquals(0,reads.get());assertEquals(750_000,coordinator.telemetry().lastTickNanos());
            coordinator.beginTick(1);coordinator.endTick();assertEquals(64,reads.get());
            assertEquals(CaptureStatus.READY,coordinator.finish(Reason.MANUAL).get(5,TimeUnit.SECONDS).status());
        }
    }
    @Test void nestedWorkScopesChargeActualTimeOnce()throws Exception{
        AtomicLong nanos=new AtomicLong();
        try(var coordinator=new CaptureCoordinator(CaptureSettings.DEFAULT,nanos::get)){
            coordinator.start(request("nested_work")).get(5,TimeUnit.SECONDS);coordinator.beginTick(0);
            coordinator.runCaptureWork(()->{nanos.addAndGet(200_000);coordinator.runCaptureWork(()->nanos.addAndGet(300_000));nanos.addAndGet(100_000);});
            assertEquals(150_000,coordinator.cooperativeNanosRemaining());coordinator.endTick();assertEquals(600_000,coordinator.telemetry().lastTickNanos());
            assertEquals(CaptureStatus.READY,coordinator.finish(Reason.MANUAL).get(5,TimeUnit.SECONDS).status());
        }
    }
    @Test void copied4096RemainsPendingUntilFreezeIsActuallyAccepted()throws Exception{
        AtomicLong nanos=new AtomicLong();AtomicInteger reads=new AtomicInteger(),auxReads=new AtomicInteger();
        ByteBudget budget=new ByteBudget(CaptureSettings.DEFAULT.storageLimits().managedBytes());
        try(var coordinator=new CaptureCoordinator(CaptureSettings.DEFAULT,nanos::get,FrameSink.JOURNAL,budget)){
            coordinator.start(request("pending_freeze_telemetry")).get(5,TimeUnit.SECONDS);
            int state=coordinator.blockState("minecraft:stone",Map.of());
            SectionSource source=new SectionSource(){
                public int readCell(SectionRef ref,int index){
                    reads.incrementAndGet();
                    // Exhaust this tick exactly at the final native read: copy is complete, freeze has not run.
                    if(index==4095)nanos.addAndGet(CaptureSettings.DEFAULT.cooperativeNanos());
                    return state;
                }
                public boolean current(SectionRef ref){return true;}
                public CaptureAux snapshotAux(SectionRef ref){auxReads.incrementAndGet();return CaptureAux.UNKNOWN;}
            };
            coordinator.beginTick(0);SectionRef ref=coordinator.acquireSection(new SectionPos(0,4,0),source);coordinator.endTick();
            CaptureTelemetry pending=coordinator.telemetry();
            assertEquals(4096,reads.get());assertEquals(0,auxReads.get());
            assertEquals(1,pending.registeredSections());assertEquals(1,pending.builders());assertEquals(0,pending.frozenSections());
            assertEquals(Integer.valueOf(4096),pending.builderCursors().get(ref),"Completed copy must remain pending while deadline prevents freeze");
            coordinator.beginTick(1);coordinator.endTick();CaptureTelemetry frozen=coordinator.telemetry();
            assertEquals(4096,reads.get(),"Freeze must not reread copied cells");assertEquals(1,auxReads.get());
            assertEquals(1,frozen.registeredSections());assertEquals(0,frozen.builders());assertEquals(1,frozen.frozenSections());
            assertFalse(frozen.builderCursors().containsKey(ref),"Only accepted freeze removes the active section from pending builders");
            assertEquals(CaptureStatus.READY,coordinator.finish(Reason.MANUAL).get(5,TimeUnit.SECONDS).status());assertEquals(0,budget.used());
        }
    }
    @Test void workCallbacksStayDormantOffAndFailureClosesWithAnExplicitPartialPrefix()throws Exception{
        AtomicInteger callbacks=new AtomicInteger();ByteBudget budget=new ByteBudget(CaptureSettings.DEFAULT.storageLimits().managedBytes());
        try(var coordinator=new CaptureCoordinator(CaptureSettings.DEFAULT,()->0L,FrameSink.JOURNAL,budget)){
            coordinator.runCaptureWork(callbacks::incrementAndGet);assertEquals(0,callbacks.get());assertFalse(coordinator.workerAlive());assertEquals(0,budget.used());
            coordinator.start(request("work_failure")).get(5,TimeUnit.SECONDS);coordinator.beginTick(0);
            assertDoesNotThrow(()->coordinator.runCaptureWork(()->{callbacks.incrementAndGet();throw new IllegalStateException("injected observer failure");}));
            CaptureResult result=coordinator.completion().get(5,TimeUnit.SECONDS);assertEquals(CaptureStatus.INCOMPLETE,result.status());assertTrue(result.reason().contains("PLATFORM_CAPTURE_WORK"));assertEquals(0,budget.used());
            coordinator.runCaptureWork(callbacks::incrementAndGet);assertEquals(1,callbacks.get());assertFalse(coordinator.active());
        }
    }
}
