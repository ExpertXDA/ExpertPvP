package dev.expertpvp.replay.capture;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.timeline.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

final class CaptureSharedTimelineTest {
    @TempDir Path directory;
    private StartRequest request(String name){return new StartRequest(directory.resolve(name+".eprj"),new Header(UUID.randomUUID(),0,774,1),
            new Meta("{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false}}"),
            new EpochSpec("minecraft:overworld",0,64,0,Reason.MANUAL,null));}
    private static UserMarker marker(long id){return new UserMarker(false,id,0,null,null,"Own marker");}
    private static List<TimedEvent> events(Path file)throws Exception{
        List<TimedEvent> events=new ArrayList<>();try(EprjJournalReader reader=new EprjJournalReader(file,EprjLimits.DEFAULT)){
            for(int i=0;i<reader.frameCount();i++)try(var lease=reader.leaseFrame(i)){if(lease.frame().payload() instanceof EventBatch batch)events.addAll(batch.events());}
        }return events;
    }
    @Test void semanticStampIsPreservedWithoutASecondAllocationAndWorkersNeverTouchTimeline()throws Exception{
        AtomicLong nanos=new AtomicLong();Thread owner=Thread.currentThread();MatchTimeline delegate=new MatchTimeline(nanos::get);
        EventTimeline timeline=new EventTimeline(){
            public long timeUs(){assertSame(owner,Thread.currentThread());return delegate.timeUs();}
            public long lastAllocatedEventSeq(){assertSame(owner,Thread.currentThread());return delegate.lastAllocatedEventSeq();}
            public TimelineStamp next(long tick){assertSame(owner,Thread.currentThread());return delegate.next(tick);}
        };
        try(CaptureCoordinator capture=new CaptureCoordinator(CaptureSettings.DEFAULT,nanos::get,FrameSink.JOURNAL,null,timeline)){
            capture.start(request("same_stamp")).get(5,TimeUnit.SECONDS);capture.beginTick(1);nanos.set(17_000);
            TimelineStamp semantic=timeline.next(1);assertTrue(capture.emitStamped(semantic,marker(1)));assertEquals(semantic.eventSeq(),timeline.lastAllocatedEventSeq());capture.endTick();
            CaptureResult result=capture.finish(Reason.MANUAL).get(5,TimeUnit.SECONDS);assertEquals(CaptureStatus.READY,result.status());
            TimedEvent actual=events(result.journal()).stream().filter(e->e.event() instanceof UserMarker).findFirst().orElseThrow();
            assertEquals(new Stamp(semantic.timeUs(),semantic.eventSeq(),semantic.clientTickSeq()),actual.stamp());
        }
    }
    @Test void freshMidMatchFileStartsAtCurrentNamespaceWithHolesAndCurrentTime()throws Exception{
        AtomicLong nanos=new AtomicLong();MatchTimeline timeline=new MatchTimeline(nanos::get);for(int i=0;i<1000;i++)timeline.next(4);nanos.set(50_000_000);
        try(CaptureCoordinator capture=new CaptureCoordinator(CaptureSettings.DEFAULT,nanos::get,FrameSink.JOURNAL,null,timeline)){
            capture.start(request("mid_match"),4).get(5,TimeUnit.SECONDS);
            CaptureResult result=capture.finish(Reason.MODULE_DISABLED).get(5,TimeUnit.SECONDS);assertEquals(CaptureStatus.READY,result.status());
            List<TimedEvent> written=events(result.journal());assertEquals(1001,written.getFirst().stamp().eventSeq());assertEquals(50_000,written.getFirst().stamp().timeUs());assertEquals(4,written.getFirst().stamp().clientTickSeq());
            assertEquals(1001,timeline.lastAllocatedEventSeq(),"Checkpoint/finish must not allocate a domain event ID");
        }
    }
    @Test void acceptedPreludePrecedesAirAndEpochAndKeepsItsOriginalIdentity()throws Exception{
        AtomicLong nanos=new AtomicLong();MatchTimeline timeline=new MatchTimeline(nanos::get);TimelineStamp accepted=timeline.next(7);UUID match=UUID.randomUUID();
        MatchRoundEvent boundary=new MatchRoundEvent(MatchSignal.ACCEPTED,match,null,null,"own-qa",1,"accepted",SignalSource.SYSTEM,1,
                List.of(new Participant(UUID.randomUUID(),null,"Owner")),Outcome.UNKNOWN,Reason.UNSPECIFIED);
        try(CaptureCoordinator capture=new CaptureCoordinator(CaptureSettings.DEFAULT,nanos::get,FrameSink.JOURNAL,null,timeline)){
            capture.start(request("prelude"),List.of(new TimedEvent(new Stamp(accepted.timeUs(),accepted.eventSeq(),accepted.clientTickSeq()),boundary))).get(5,TimeUnit.SECONDS);
            CaptureResult result=capture.finish(Reason.MANUAL).get(5,TimeUnit.SECONDS);assertEquals(CaptureStatus.READY,result.status());
            try(EprjJournalReader reader=new EprjJournalReader(result.journal(),EprjLimits.DEFAULT)){
                assertEquals(EprjJournalReader.Status.READY,reader.status());assertEquals(FrameType.MATCH_ROUND_EVENTS,reader.readFrame(1).type());assertEquals(FrameType.BLOCK_DICTIONARY,reader.readFrame(2).type());
            }
            List<TimedEvent> written=events(result.journal());assertEquals(boundary,written.getFirst().event());assertEquals(1,written.getFirst().stamp().eventSeq());assertEquals(2,written.get(1).stamp().eventSeq());
        }
    }
    @Test void rejectedSemantic100ProducesFreshGap101InsteadOfAliasingTheLostObservation()throws Exception{
        CaptureSettings d=CaptureSettings.DEFAULT;CaptureSettings settings=new CaptureSettings(d.cellsPerTick(),1,d.cooperativeNanos(),d.budgetCheckCells(),d.residentSections(),d.entityTracks(),d.participantReserve(),d.queueBytes(),d.checkpointIntervalUs(),d.storageLimits());
        AtomicLong nanos=new AtomicLong();MatchTimeline timeline=new MatchTimeline(nanos::get);ByteBudget budget=new ByteBudget(d.storageLimits().managedBytes());
        try(CaptureCoordinator capture=new CaptureCoordinator(settings,nanos::get,FrameSink.JOURNAL,budget,timeline)){
            capture.start(request("fresh_gap")).get(5,TimeUnit.SECONDS);while(timeline.lastAllocatedEventSeq()<98)timeline.next(0);capture.beginTick(1);
            TimelineStamp accepted=timeline.next(1),lost=timeline.next(1);assertEquals(99,accepted.eventSeq());assertEquals(100,lost.eventSeq());
            assertTrue(capture.emitStamped(accepted,marker(1)));assertFalse(capture.emitStamped(lost,marker(2)));
            CaptureResult result=capture.completion().get(5,TimeUnit.SECONDS);assertEquals(CaptureStatus.INCOMPLETE,result.status());assertFalse(Files.exists(request("fresh_gap").targetEprj()));
            TimedEvent gap=events(result.part()).stream().filter(e->e.event() instanceof GapEvent).findFirst().orElseThrow();
            assertEquals(101,gap.stamp().eventSeq());assertEquals(Long.valueOf(100),((GapEvent)gap.event()).firstMissingSeq());assertNull(((GapEvent)gap.event()).lastMissingSeq());
            assertTrue(events(result.part()).stream().noneMatch(e->e.stamp().eventSeq()==100));assertEquals(101,timeline.lastAllocatedEventSeq());assertEquals(0,budget.used());
        }
    }
    @Test void foreignPreludeReferencesAreRejectedBeforeAllocatingWorkerResources(){
        MatchTimeline timeline=new MatchTimeline(()->0);TimelineStamp stamp=timeline.next(0);
        MatchRoundEvent invalid=new MatchRoundEvent(MatchSignal.ACCEPTED,UUID.randomUUID(),null,1L,"own-qa",1,"accepted",SignalSource.SYSTEM,1,List.of(),Outcome.UNKNOWN,Reason.UNSPECIFIED);
        try(CaptureCoordinator capture=new CaptureCoordinator(CaptureSettings.DEFAULT,()->0,FrameSink.JOURNAL,null,timeline)){
            assertThrows(IllegalArgumentException.class,()->capture.start(request("bad_prelude"),List.of(new TimedEvent(new Stamp(stamp.timeUs(),stamp.eventSeq(),stamp.clientTickSeq()),invalid))));
            assertFalse(capture.workerAlive());assertNull(capture.sharedBudget());
        }
    }
    @Test void exhaustedNamespaceKeepsPartialPrefixWithoutInventingOrReusingAGapIdentity()throws Exception{
        AtomicInteger allocations=new AtomicInteger();EventTimeline timeline=new EventTimeline(){
            public long timeUs(){return 0;}
            public long lastAllocatedEventSeq(){return allocations.get()==0?0:Long.MAX_VALUE;}
            public TimelineStamp next(long tick){if(allocations.getAndIncrement()==0)return new TimelineStamp(0,Long.MAX_VALUE,tick);throw new ArithmeticException("namespace exhausted");}
        };
        ByteBudget budget=new ByteBudget(EprjLimits.DEFAULT.managedBytes());
        try(CaptureCoordinator capture=new CaptureCoordinator(CaptureSettings.DEFAULT,()->0,FrameSink.JOURNAL,budget,timeline)){
            capture.start(request("exhausted_namespace")).get(5,TimeUnit.SECONDS);
            assertFalse(capture.worldChanged("minecraft:overworld",16,64,0,Reason.ORIGIN_RANGE));
            CaptureResult result=capture.completion().get(5,TimeUnit.SECONDS);assertEquals(CaptureStatus.INCOMPLETE,result.status());assertTrue(result.reason().contains("GAP_ID_UNAVAILABLE"));
            List<TimedEvent> written=events(result.part());assertEquals(1,written.size());assertEquals(Long.MAX_VALUE,written.getFirst().stamp().eventSeq());
            assertFalse(written.getFirst().event() instanceof GapEvent);assertEquals(0,budget.used());
        }
    }
}
