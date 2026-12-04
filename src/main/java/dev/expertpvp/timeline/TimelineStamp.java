package dev.expertpvp.timeline;

/** Shared observation identity, independent of analytics and the replay wire DTOs. */
public record TimelineStamp(long timeUs,long eventSeq,long clientTickSeq) implements Comparable<TimelineStamp> {
    public TimelineStamp{if(timeUs<0||eventSeq<1||clientTickSeq<0)throw new IllegalArgumentException("Invalid timeline stamp");}
    @Override public int compareTo(TimelineStamp other){int time=Long.compare(timeUs,other.timeUs);return time!=0?time:Long.compare(eventSeq,other.eventSeq);}
}
