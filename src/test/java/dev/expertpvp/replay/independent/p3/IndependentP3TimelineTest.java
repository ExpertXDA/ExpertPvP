package dev.expertpvp.replay.independent.p3;

import dev.expertpvp.timeline.MatchTimeline;
import dev.expertpvp.timeline.TimelineStamp;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

/** Expected literals come from the shared owner/monotonic/identity contract, not codec round trips. */
final class IndependentP3TimelineTest {
    @Test void sameTimeObservationsHaveUniqueOrderedStableIdsAndSeparateClientTickSequence(){
        AtomicLong clock=new AtomicLong(700_000_000);MatchTimeline timeline=new MatchTimeline(clock::get);
        assertEquals(new TimelineStamp(0,1,17),timeline.next(17));
        assertEquals(new TimelineStamp(0,2,17),timeline.next(17));
        clock.addAndGet(12_345_000);
        assertEquals(new TimelineStamp(12_345,3,18),timeline.next(18));
        assertEquals(3,timeline.lastAllocatedEventSeq());
        assertTrue(new TimelineStamp(12_345,3,18).compareTo(new TimelineStamp(12_345,2,18))>0);
    }

    @Test void clockRegressionCannotRewindPreviouslyPublishedMatchTime(){
        AtomicLong clock=new AtomicLong(100_000);MatchTimeline timeline=new MatchTimeline(clock::get);
        clock.set(2_100_999);assertEquals(new TimelineStamp(2000,1,1),timeline.next(1));
        clock.set(50_000);assertEquals(2000,timeline.timeUs());
        assertEquals(new TimelineStamp(2000,2,2),timeline.next(2));
        clock.set(3_100_000);assertEquals(new TimelineStamp(3000,3,3),timeline.next(3));
    }

    @Test void rejectedBackwardTickDoesNotConsumeAnEventId(){
        MatchTimeline timeline=new MatchTimeline(()->0L);assertEquals(1,timeline.next(100).eventSeq());
        assertThrows(IllegalArgumentException.class,()->timeline.next(99));
        assertEquals(1,timeline.lastAllocatedEventSeq());
        assertEquals(new TimelineStamp(0,2,100),timeline.next(100));
    }

    @Test @Timeout(5) void workerCannotReadOwnerClockOrAllocateOrConsumeIds()throws Exception{
        MatchTimeline timeline=new MatchTimeline(()->0L);assertEquals(1,timeline.next(9).eventSeq());
        AtomicReference<Throwable> failure=new AtomicReference<>();Thread worker=new Thread(()->{
            try{assertThrows(IllegalStateException.class,timeline::timeUs);assertThrows(IllegalStateException.class,timeline::lastAllocatedEventSeq);assertThrows(IllegalStateException.class,()->timeline.next(10));}
            catch(Throwable problem){failure.set(problem);}
        },"P3-independent-worker-allocation-probe");worker.start();worker.join(2000);
        assertFalse(worker.isAlive());if(failure.get()!=null)throw new AssertionError(failure.get());
        assertEquals(new TimelineStamp(0,2,10),timeline.next(10));
    }

    @Test void preexistingThousandObservationsRemainInOneNamespaceAcrossConsumerToggleBoundaries(){
        AtomicLong clock=new AtomicLong();MatchTimeline timeline=new MatchTimeline(clock::get);
        for(int index=1;index<=1000;index++){clock.addAndGet(1000);assertEquals(index,timeline.next(index).eventSeq());}
        // These are observations after a new consumer subscribes, not a new logical match allocator.
        assertEquals(new TimelineStamp(1000,1001,1000),timeline.next(1000));
        clock.addAndGet(1000);assertEquals(new TimelineStamp(1001,1002,1001),timeline.next(1001));
    }
}
