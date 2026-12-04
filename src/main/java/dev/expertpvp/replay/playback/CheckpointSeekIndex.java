package dev.expertpvp.replay.playback;

import dev.expertpvp.replay.model.EprjModel.*;
import java.util.*;

/** Compact derived seek index, holding offsets rather than decoded checkpoint/section payloads. */
public final class CheckpointSeekIndex implements AutoCloseable {
    public static final int MAX_ENTRIES=1_000_000;
    private long[] times,sequences,offsets,epochs;
    private boolean closed;
    public CheckpointSeekIndex(FinalIndex index,long journalBytes){
        this(index.checkpoints(),journalBytes);
    }
    /** Iterate an admitted locator view directly, without materializing a DTO list of every checkpoint. */
    public CheckpointSeekIndex(List<CheckpointIndex> entries,long journalBytes){
        if(entries.size()>MAX_ENTRIES||journalBytes<64)throw new IllegalArgumentException("Invalid seek index size");
        int count=entries.size();times=new long[count];sequences=new long[count];offsets=new long[count];epochs=new long[count];
        Stamp previous=null;long previousOffset=-1;
        for(int i=0;i<count;i++){
            CheckpointIndex entry=entries.get(i);Stamp stamp=new Stamp(entry.timeUs(),entry.eventSeq(),0);
            if(previous!=null&&(stamp.compareTo(previous)<=0||entry.eventSeq()<previous.eventSeq())||entry.frameOffset()<64||entry.frameOffset()>=journalBytes
                ||entry.frameOffset()<=previousOffset||entry.epochId()<0)throw new IllegalArgumentException("Invalid checkpoint index entry");
            times[i]=entry.timeUs();sequences[i]=entry.eventSeq();offsets[i]=entry.frameOffset();epochs[i]=entry.epochId();previous=stamp;previousOffset=entry.frameOffset();
        }
    }
    public int size(){return times.length;}
    public long managedBytes(){return times.length*32L;}
    public Optional<CheckpointIndex> floor(Stamp target){return floor(target,null);}
    public Optional<CheckpointIndex> floor(Stamp target,Long epochId){
        if(closed)throw new IllegalStateException("Seek index is closed");
        int low=0,high=times.length-1,found=-1;
        while(low<=high){int mid=(low+high)>>>1;
            if(times[mid]<target.timeUs()||times[mid]==target.timeUs()&&sequences[mid]<=target.eventSeq()){found=mid;low=mid+1;}else high=mid-1;}
        while(found>=0){if(epochId==null||epochs[found]==epochId)return Optional.of(new CheckpointIndex(times[found],sequences[found],offsets[found],epochs[found]));found--;}
        return Optional.empty();
    }
    @Override public void close(){closed=true;times=new long[0];sequences=new long[0];offsets=new long[0];epochs=new long[0];}
}
