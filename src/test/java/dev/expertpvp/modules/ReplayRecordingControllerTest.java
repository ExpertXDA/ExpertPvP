package dev.expertpvp.modules;

import dev.expertpvp.replay.capture.*;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.timeline.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;

final class ReplayRecordingControllerTest {
    @TempDir Path directory;
    private static final Meta META=new Meta("{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}");
    private static ReplayRecordingController.Context context(){return new ReplayRecordingController.Context(UUID.randomUUID(),UUID.randomUUID(),META,new EpochSpec("minecraft:overworld",0,64,0,Reason.MANUAL,null),false,"Own test segment");}
    private static UserMarker marker(long id){return new UserMarker(false,id,0,null,null,"Own fixture");}
    private static final class Counts {
        final Thread owner=Thread.currentThread();final AtomicInteger created=new AtomicInteger(),starts=new AtomicInteger(),ticks=new AtomicInteger(),closes=new AtomicInteger(),participantUpdates=new AtomicInteger();
    }
    private static ReplayRecordingController.DriverFactory drivers(Counts counts,Consumer<CaptureCoordinator> start,Consumer<CaptureCoordinator> tick,boolean failClose){
        return (capture,settings,participants)->{
            assertSame(counts.owner,Thread.currentThread());counts.created.incrementAndGet();
            return new ReplayRecordingController.Driver(){
                public void start(){assertSame(counts.owner,Thread.currentThread());counts.starts.incrementAndGet();start.accept(capture);}
                public void tick(){assertSame(counts.owner,Thread.currentThread());counts.ticks.incrementAndGet();tick.accept(capture);}
                public Optional<TrackRef> capturedTrack(UUID uuid){assertSame(counts.owner,Thread.currentThread());return Optional.of(new TrackRef(11,0));}
                public void setParticipants(Set<UUID> values){assertSame(counts.owner,Thread.currentThread());counts.participantUpdates.incrementAndGet();assertThrows(UnsupportedOperationException.class,()->values.add(UUID.randomUUID()));}
                public void close(){assertSame(counts.owner,Thread.currentThread());counts.closes.incrementAndGet();if(failClose)throw new IllegalStateException("Injected close failure");}
            };
        };
    }
    private static FrameSink.Factory ownerCheckedWriter(Thread owner){return (request,settings,budget)->{
        assertNotSame(owner,Thread.currentThread(),"Opening the journal on the client is forbidden");return FrameSink.JOURNAL.open(request,settings,budget);
    };}
    private static ReplayRecordingController.ClosedSegment await(ReplayRecordingController controller)throws Exception{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(!controller.completion().isDone()&&System.nanoTime()<deadline){controller.poll();Thread.sleep(1);}
        controller.poll();return controller.completion().get(1,TimeUnit.SECONDS);
    }
    private static List<TimedEvent> events(Path path)throws Exception{
        List<TimedEvent> all=new ArrayList<>();try(EprjJournalReader reader=new EprjJournalReader(path,EprjLimits.DEFAULT)){
            for(int i=0;i<reader.frameCount();i++)try(var lease=reader.leaseFrame(i)){if(lease.frame().payload() instanceof EventBatch batch)all.addAll(batch.events());}
        }return all;
    }
    @Test void disabledControllerDoesNotOpenFilesCreateDriverOrRunCallbacks(){
        Counts counts=new Counts();AtomicInteger opens=new AtomicInteger();Path root=directory.resolve("still-absent");
        try(ReplayRecordingController controller=new ReplayRecordingController(root,drivers(counts,c->{},c->{},false),(request,settings,budget)->{opens.incrementAndGet();throw new AssertionError("OFF writer");})){
            controller.beginTick(1);controller.sample();controller.endTick();controller.setParticipants(Set.of());
            assertFalse(controller.emitStamped(new TimelineStamp(0,1,1),marker(1)));assertTrue(controller.capturedTrack(UUID.randomUUID()).isEmpty());
            assertFalse(controller.active());assertFalse(controller.busy());assertEquals(CaptureStatus.OFF,controller.status());assertNull(controller.sharedBudget());
            assertEquals(0,counts.created.get());assertEquals(0,opens.get());assertFalse(Files.exists(root));assertEquals(0,controller.diagnostics().capture().totalCellsCopied());
        }
    }
    @Test void eagerBootstrapRunsOnceAndClosedRangeUsesAcceptedTailInsteadOfLateSharedIds()throws Exception{
        Counts counts=new Counts();AtomicLong nanos=new AtomicLong();MatchTimeline timeline=new MatchTimeline(nanos::get);ByteBudget budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
        var metadata=context();
        try(ReplayRecordingController controller=new ReplayRecordingController(directory.resolve("actual"),drivers(counts,c->assertTrue(c.emit(marker(1))),c->assertTrue(c.emit(marker(2))),false),ownerCheckedWriter(counts.owner),budget)){
            assertTrue(controller.start(metadata,timeline,CaptureSettings.DEFAULT,0,List.of(),Set.of(UUID.randomUUID())));
            assertFalse(controller.completion().isDone());assertEquals(1,counts.starts.get());assertEquals(0,counts.ticks.get());assertEquals(1,controller.contextEpochId());
            controller.beginTick(0);controller.sample();controller.endTick();assertEquals(0,counts.ticks.get(),"Startup tick must not be sampled twice");
            controller.beginTick(1);controller.beginTick(1);controller.sample();controller.sample();controller.endTick();assertEquals(1,counts.ticks.get());
            assertEquals(3,controller.diagnostics().lastSeq());for(int i=0;i<50;i++)timeline.next(1);long unrecorded=timeline.lastAllocatedEventSeq();nanos.set(5_000_000);
            CompletableFuture<ReplayRecordingController.ClosedSegment> future=controller.finish(Reason.MODULE_DISABLED,5000,unrecorded,true,"Recording disabled");
            assertSame(future,controller.finish(Reason.MODULE_DISABLED,5000,unrecorded,true,"Duplicate finish"));
            var closed=future.get(5,TimeUnit.SECONDS);controller.poll();assertFalse(controller.busy());assertEquals(1,counts.closes.get());
            assertEquals(CaptureStatus.READY,closed.captureResult().status(),closed.captureResult().reason());assertTrue(closed.logicalPartial());assertEquals(1,closed.firstSeq());assertEquals(3,closed.lastSeq());assertEquals(5000,closed.endUs());assertEquals(metadata,closed.context());assertEquals(0,budget.used());
            try(EprjJournalReader reader=new EprjJournalReader(closed.captureResult().journal(),EprjLimits.DEFAULT)){
                assertEquals(EprjJournalReader.Status.READY,reader.status());assertEquals(774,reader.header().protocolId());assertEquals(1,reader.header().requiredFlags());
            }
            assertEquals(3,events(closed.captureResult().journal()).size());assertEquals(unrecorded,timeline.lastAllocatedEventSeq());
        }
    }
    @Test void blockedWorkerSealingIsNonblockingAndRefusesASecondSession()throws Exception{
        Counts counts=new Counts();CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);AtomicInteger opens=new AtomicInteger();
        FrameSink.Factory slow=(request,settings,budget)->{
            assertNotSame(counts.owner,Thread.currentThread());opens.incrementAndGet();FrameSink delegate=FrameSink.JOURNAL.open(request,settings,budget);
            return new FrameSink(){
                public void append(Frame frame)throws IOException{delegate.append(frame);}
                public EprjJournalWriter.CommitResult commit(Reason reason)throws IOException{
                    assertNotSame(counts.owner,Thread.currentThread());entered.countDown();try{if(!release.await(5,TimeUnit.SECONDS))throw new IOException("Fixture release timeout");}catch(InterruptedException ex){Thread.currentThread().interrupt();throw new IOException(ex);}return delegate.commit(reason);
                }
                public Path targetPath(){return delegate.targetPath();}public Path partPath(){return delegate.partPath();}public Path manifestPath(){return delegate.manifestPath();}public void close()throws IOException{delegate.close();}
            };
        };
        try(ReplayRecordingController controller=new ReplayRecordingController(directory,drivers(counts,c->{},c->{},false),slow)){
            assertTrue(controller.start(context(),new MatchTimeline(),CaptureSettings.DEFAULT,0,List.of(),Set.of()));
            var sealing=controller.finish(Reason.MANUAL,0,1,false,"Observed end");
            try{
                assertTrue(entered.await(5,TimeUnit.SECONDS));assertFalse(sealing.isDone());assertTrue(controller.busy());assertFalse(controller.active());
                assertFalse(controller.start(context(),new MatchTimeline(),CaptureSettings.DEFAULT,0,List.of(),Set.of()));assertEquals(1,opens.get());assertEquals(1,counts.created.get());
                controller.beginTick(1);controller.sample();controller.endTick();assertEquals(0,counts.ticks.get());
            }finally{release.countDown();}
            assertEquals(CaptureStatus.READY,sealing.get(5,TimeUnit.SECONDS).captureResult().status());controller.poll();assertFalse(controller.busy());
            assertTrue(controller.start(context(),new MatchTimeline(),CaptureSettings.DEFAULT,0,List.of(),Set.of()));controller.finish(Reason.MANUAL,0,1,false,"Second end").get(5,TimeUnit.SECONDS);controller.poll();assertEquals(2,counts.closes.get());
        }
    }
    @Test void driverFailureKeepsExactAcceptedTailAndARealIncompleteJournal()throws Exception{
        Counts counts=new Counts();ByteBudget budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());var metadata=context();
        try(ReplayRecordingController controller=new ReplayRecordingController(directory,drivers(counts,c->{assertTrue(c.emit(marker(1)));throw new IllegalStateException("Injected driver start failure");},c->{},false),ownerCheckedWriter(counts.owner),budget)){
            assertFalse(controller.start(metadata,new MatchTimeline(),CaptureSettings.DEFAULT,0,List.of(),Set.of()));var closed=await(controller);
            assertEquals(CaptureStatus.INCOMPLETE,closed.captureResult().status());assertTrue(closed.logicalPartial());assertEquals(2,closed.lastSeq());assertEquals(1,counts.closes.get());assertEquals(0,budget.used());
            List<TimedEvent> actual=events(closed.captureResult().part());assertTrue(actual.stream().anyMatch(e->e.event() instanceof UserMarker&&e.stamp().eventSeq()==2));
            assertTrue(actual.stream().anyMatch(e->e.event() instanceof GapEvent&&e.stamp().eventSeq()==3));assertFalse(Files.exists(directory.resolve(metadata.recordingId()+".eprj")));
        }
    }
    @Test void writerOpenFailureIsIndependentAndCannotPublishReadyOrLeakDriver()throws Exception{
        Counts counts=new Counts();ByteBudget budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
        try(ReplayRecordingController controller=new ReplayRecordingController(directory,drivers(counts,c->{},c->{},false),(request,settings,shared)->{assertNotSame(counts.owner,Thread.currentThread());throw new IOException("Injected disk open failure");},budget)){
            controller.start(context(),new MatchTimeline(),CaptureSettings.DEFAULT,0,List.of(),Set.of());var closed=await(controller);
            assertEquals(CaptureStatus.IO_FAILED,closed.captureResult().status());assertTrue(closed.logicalPartial());assertEquals(counts.created.get(),counts.closes.get());assertEquals(0,budget.used());assertFalse(controller.busy());assertFalse(controller.active());
        }
    }
    @Test void closingDriverFailureCannotTurnThePartialPrefixIntoReady()throws Exception{
        Counts counts=new Counts();ByteBudget budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
        try(ReplayRecordingController controller=new ReplayRecordingController(directory,drivers(counts,c->{},c->{},true),ownerCheckedWriter(counts.owner),budget)){
            assertTrue(controller.start(context(),new MatchTimeline(),CaptureSettings.DEFAULT,0,List.of(),Set.of()));var closed=controller.finish(Reason.MANUAL,0,1,false,"Finish requested").get(5,TimeUnit.SECONDS);controller.poll();
            assertEquals(CaptureStatus.INCOMPLETE,closed.captureResult().status());assertTrue(closed.logicalPartial());assertEquals(1,counts.closes.get());assertEquals(0,budget.used());
        }
    }
    @Test void sharedBudgetRetiresOnlyRecorderOwnership()throws Exception{
        Counts counts=new Counts();ByteBudget shared=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
        try(var external=shared.reserve(4096);ReplayRecordingController controller=new ReplayRecordingController(directory,drivers(counts,c->{},c->{},false),ownerCheckedWriter(counts.owner),shared)){
            assertTrue(controller.start(context(),new MatchTimeline(),CaptureSettings.DEFAULT,0,List.of(),Set.of()));controller.finish(Reason.MANUAL,0,1,false,"End").get(5,TimeUnit.SECONDS);controller.poll();assertEquals(4096,shared.used());
        }
        assertEquals(0,shared.used());
    }
    @Test void managedDirectoryPreparationCannotReplaceAnExistingFile()throws Exception{
        Counts counts=new Counts();Path blocked=directory.resolve("keep-file");Files.writeString(blocked,"preserve this content");
        try(ReplayRecordingController controller=new ReplayRecordingController(blocked.resolve("temp"),drivers(counts,c->{},c->{},false),ownerCheckedWriter(counts.owner))){
            controller.start(context(),new MatchTimeline(),CaptureSettings.DEFAULT,0,List.of(),Set.of());var closed=await(controller);
            assertEquals(CaptureStatus.IO_FAILED,closed.captureResult().status());assertEquals("preserve this content",Files.readString(blocked));
            assertEquals(counts.created.get(),counts.closes.get());assertFalse(controller.busy());
        }
    }
    @Test void partial128CellsAreFrozenBeforeNativeLikeDriverInvalidatesItsRegistry()throws Exception{
        Thread owner=Thread.currentThread();AtomicInteger cells=new AtomicInteger(),auxReads=new AtomicInteger(),closes=new AtomicInteger();AtomicBoolean live=new AtomicBoolean(true);
        CaptureSettings defaults=CaptureSettings.DEFAULT;
        // Keep this a count/ownership test: cold JVM scheduling is not a 750us performance oracle.
        CaptureSettings settings=new CaptureSettings(128,defaults.eventChangesPerTick(),TimeUnit.SECONDS.toNanos(1),64,defaults.residentSections(),defaults.entityTracks(),defaults.participantReserve(),defaults.queueBytes(),defaults.checkpointIntervalUs(),defaults.storageLimits());
        MatchTimeline timeline=new MatchTimeline();ByteBudget budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
        ReplayRecordingController.DriverFactory factory=(capture,policy,participants)->new ReplayRecordingController.Driver(){
            int state;SectionRef section;
            final SectionSource source=new SectionSource(){
                public int readCell(SectionRef reference,int index){assertSame(owner,Thread.currentThread());assertTrue(live.get());cells.incrementAndGet();return state;}
                public boolean current(SectionRef reference){assertSame(owner,Thread.currentThread());return live.get()&&reference.equals(section);}
                public CaptureAux snapshotAux(SectionRef reference){auxReads.incrementAndGet();throw new AssertionError("Stopping a partial builder must not read uncaptured auxiliary data");}
            };
            public void start(){state=capture.blockState("minecraft:stone",Map.of());section=capture.acquireSection(new SectionPos(-1,4,-1),source);}
            public void tick(){throw new AssertionError("No extra tick is needed to stop");}
            public Optional<TrackRef> capturedTrack(UUID uuid){return Optional.empty();}
            public void setParticipants(Set<UUID> values){assertSame(owner,Thread.currentThread());}
            public void close(){
                assertSame(owner,Thread.currentThread());assertEquals(3,capture.lastAcceptedContext().eventSeq(),"Partial page must already be admitted before source invalidation");
                capture.prepareFinish();assertEquals(3,capture.lastAcceptedContext().eventSeq(),"Repeated preparation must not allocate another identity");live.set(false);closes.incrementAndGet();
            }
        };
        try(ReplayRecordingController controller=new ReplayRecordingController(directory.resolve("partial-source"),factory,ownerCheckedWriter(owner),budget)){
            assertTrue(controller.start(context(),timeline,settings,0,List.of(),Set.of()));assertEquals(128,cells.get());
            var result=controller.finish(Reason.MODULE_DISABLED,timeline.timeUs(),timeline.lastAllocatedEventSeq(),true,"Partial warm stop").get(5,TimeUnit.SECONDS);controller.poll();
            assertEquals(CaptureStatus.READY,result.captureResult().status(),result.captureResult().reason());assertTrue(result.logicalPartial());assertEquals(128,cells.get());assertEquals(0,auxReads.get());assertEquals(1,closes.get());assertEquals(3,result.lastSeq());
            try(EprjJournalReader reader=new EprjJournalReader(result.captureResult().journal(),EprjLimits.DEFAULT)){
                SectionState last=null;for(int i=0;i<reader.frameCount();i++)try(var lease=reader.leaseFrame(i)){if(lease.frame().payload() instanceof EventBatch batch)for(TimedEvent event:batch.events())if(event.event() instanceof SectionState state)last=state;}
                assertNotNull(last);assertEquals(Coverage.UNKNOWN,last.coverage());
                try(var lease=reader.leasePage(last.pageId())){
                    SectionPage page=lease.page();assertEquals(KnownMaskMode.BITSET,page.knownMode());
                    for(int i=0;i<16;i++)assertEquals(255,page.knownMask().at(i)&255);for(int i=16;i<512;i++)assertEquals(0,page.knownMask().at(i)&255);
                    assertEquals(0,page.blockLight().size());assertEquals(0,page.skyLight().size());
                }
            }
            assertEquals(0,budget.used());
        }
    }
}
