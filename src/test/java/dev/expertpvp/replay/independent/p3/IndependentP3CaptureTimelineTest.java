package dev.expertpvp.replay.independent.p3;

import dev.expertpvp.replay.capture.*;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.timeline.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real writer/reader verification of the shared identity boundary; no Minecraft or production reflection. */
final class IndependentP3CaptureTimelineTest {
    @TempDir Path directory;
    private static final class TrackingTimeline implements EventTimeline {
        final Thread owner=Thread.currentThread();final MatchTimeline delegate;final AtomicInteger foreign=new AtomicInteger();
        final Set<String> callers=Collections.synchronizedSet(new LinkedHashSet<>());
        TrackingTimeline(AtomicLong clock){delegate=new MatchTimeline(clock::get);}
        private void checkThread(){callers.add(Thread.currentThread().getName());if(Thread.currentThread()!=owner)foreign.incrementAndGet();}
        public long timeUs(){checkThread();return delegate.timeUs();}
        public long lastAllocatedEventSeq(){checkThread();return delegate.lastAllocatedEventSeq();}
        public TimelineStamp next(long tick){checkThread();return delegate.next(tick);}
    }
    private StartRequest request(String name){
        return new StartRequest(directory.resolve(name+".eprj"),new Header(UUID.randomUUID(),0,774,1),new Meta("{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}"),new EpochSpec("minecraft:overworld",0,64,0,Reason.MATCH_START,1L));
    }
    private CaptureSettings settings(int events){var d=CaptureSettings.DEFAULT;return new CaptureSettings(d.cellsPerTick(),events,Long.MAX_VALUE/4,d.budgetCheckCells(),d.residentSections(),d.entityTracks(),d.participantReserve(),d.queueBytes(),d.checkpointIntervalUs(),d.storageLimits());}
    private static List<TimedEvent> readEvents(Path path)throws Exception{
        List<TimedEvent> events=new ArrayList<>();try(var reader=new EprjJournalReader(path,EprjLimits.DEFAULT)){for(int index=0;index<reader.frameCount();index++){var frame=reader.readFrame(index);if(frame.payload() instanceof EventBatch batch)events.addAll(batch.events());}}return events;
    }

    @Test @Timeout(20) void toggle07_freshRecorderAfterSharedSequence1000DoesNotResetIdsOrUseWorkerAllocator()throws Exception{
        AtomicLong clock=new AtomicLong(123_000_000);var timeline=new TrackingTimeline(clock);
        for(int i=0;i<1000;i++)timeline.next(3);assertEquals(1000,timeline.lastAllocatedEventSeq());
        var budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());var capture=new CaptureCoordinator(settings(2048),clock::get,FrameSink.JOURNAL,budget,timeline);
        try(AutoCloseable cleanup=()->capture.finish(Reason.CANCELLED).get(10,TimeUnit.SECONDS)){
        capture.start(request("fresh-after1000"),3).get(10,TimeUnit.SECONDS);capture.beginTick(3);
        TimelineStamp note=timeline.next(3);assertEquals(1002,note.eventSeq());
        assertTrue(capture.emitStamped(note,new UserMarker(false,7,note.timeUs(),note.eventSeq(),null,"Literal P3 note")));capture.endTick();
        var result=capture.finish(Reason.MODULE_DISABLED).get(10,TimeUnit.SECONDS);assertEquals(CaptureStatus.READY,result.status());
        var events=readEvents(result.journal());assertEquals(1001,events.getFirst().stamp().eventSeq());assertInstanceOf(EpochBegin.class,events.getFirst().event());
        var stored=events.stream().filter(event->event.event() instanceof UserMarker).findFirst().orElseThrow();assertEquals(new Stamp(note.timeUs(),1002,3),stored.stamp());
        assertEquals(0,timeline.foreign.get(),"Capture worker accessed the owner-only timeline");assertEquals(Set.of(Thread.currentThread().getName()),timeline.callers);assertEquals(0,budget.used());assertTrue(result.telemetry().workerTerminated());
        }
    }

    @Test @Timeout(20) void lostObservation100GetsFreshGap101WithoutReusingTheLostStableIdentity()throws Exception{
        AtomicLong clock=new AtomicLong();var timeline=new TrackingTimeline(clock);var capture=new CaptureCoordinator(settings(1),clock::get,FrameSink.JOURNAL,new ByteBudget(EprjLimits.DEFAULT.managedBytes()),timeline);
        try(AutoCloseable cleanup=()->capture.finish(Reason.CANCELLED).get(10,TimeUnit.SECONDS)){
        capture.start(request("gap-after100")).get(10,TimeUnit.SECONDS);
        while(timeline.lastAllocatedEventSeq()<98)timeline.next(1);capture.beginTick(1);
        var accepted=timeline.next(1);assertEquals(99,accepted.eventSeq());assertTrue(capture.emitStamped(accepted,new UserMarker(false,1,0,99L,null,"accepted99")));
        var lost=timeline.next(1);assertEquals(100,lost.eventSeq());assertFalse(capture.emitStamped(lost,new UserMarker(false,2,0,100L,null,"lost100")));
        var result=capture.finish(Reason.MANUAL).get(10,TimeUnit.SECONDS);assertEquals(CaptureStatus.INCOMPLETE,result.status());assertNull(result.journal());
        var events=readEvents(result.part());assertFalse(events.stream().anyMatch(event->event.stamp().eventSeq()==100));
        var gap=events.stream().filter(event->event.event() instanceof GapEvent).findFirst().orElseThrow();assertEquals(101,gap.stamp().eventSeq());assertEquals(Reason.EVENT_OVERFLOW,((GapEvent)gap.event()).reason());assertTrue(gap.stamp().eventSeq()>lost.eventSeq());
        assertEquals(0,timeline.foreign.get());assertEquals(0,result.telemetry().managedUsedBytes());assertTrue(result.telemetry().workerTerminated());
        }
    }
}
