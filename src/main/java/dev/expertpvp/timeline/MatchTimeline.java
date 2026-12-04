package dev.expertpvp.timeline;

import java.util.Objects;
import java.util.function.LongSupplier;

/** One monotonic namespace per logical match, preserved across independent module toggles/segments. */
public final class MatchTimeline implements EventTimeline {
    private final Thread owner=Thread.currentThread();
    private final LongSupplier clock;
    private final long began;
    private long lastUs,sequence,lastTick;
    public MatchTimeline(){this(System::nanoTime);}
    public MatchTimeline(LongSupplier nanoClock){clock=Objects.requireNonNull(nanoClock);began=clock.getAsLong();}
    private void requireOwner(){if(Thread.currentThread()!=owner)throw new IllegalStateException("Timeline allocation outside client owner");}
    @Override public long timeUs(){requireOwner();long elapsed=clock.getAsLong()-began;lastUs=Math.max(lastUs,elapsed<0?0:elapsed/1000);return lastUs;}
    @Override public long lastAllocatedEventSeq(){requireOwner();return sequence;}
    @Override public TimelineStamp next(long clientTickSeq){
        requireOwner();if(clientTickSeq<lastTick||clientTickSeq<0)throw new IllegalArgumentException("Client tick sequence moved backwards");
        sequence=Math.addExact(sequence,1);lastTick=clientTickSeq;return new TimelineStamp(timeUs(),sequence,clientTickSeq);
    }
}
