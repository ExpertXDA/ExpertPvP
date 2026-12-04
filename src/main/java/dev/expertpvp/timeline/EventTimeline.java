package dev.expertpvp.timeline;

/** Client-owned allocator; file/seek workers receive immutable stamps, never this object. */
public interface EventTimeline {
    long timeUs();
    long lastAllocatedEventSeq();
    TimelineStamp next(long clientTickSeq);
}
