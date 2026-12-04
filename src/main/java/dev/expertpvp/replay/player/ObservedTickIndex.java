package dev.expertpvp.replay.player;

import dev.expertpvp.replay.model.EprjModel.Stamp;
import dev.expertpvp.replay.storage.*;
import java.util.*;

/** Compact ends of actual recorded client ticks. One-step means the next observed tick end, never one rendered frame. */
public final class ObservedTickIndex implements AutoCloseable {
    private static final int CHUNK=1024,MAX_TICKS=1_000_000;
    private final List<long[]> chunks=new ArrayList<>();private final ByteBudget.Account account;
    private int size;private boolean closed;
    public ObservedTickIndex(ByteBudget budget){account=Objects.requireNonNull(budget).account();}
    public int size(){return size;}
    public void accept(Stamp stamp)throws EprjException{
        if(closed)throw new IllegalStateException("Tick index closed");Objects.requireNonNull(stamp);
        if(size>0){Stamp last=get(size-1);if(stamp.compareTo(last)<=0||stamp.clientTickSeq()<last.clientTickSeq())throw new IllegalArgumentException("Observed tick order");
            if(stamp.clientTickSeq()==last.clientTickSeq()){put(size-1,stamp);return;}}
        if(size>=MAX_TICKS)throw new EprjException("TICK_INDEX_LIMIT","Observed tick index cap");
        if(size%CHUNK==0){account.grow(CHUNK*3L*Long.BYTES+64);chunks.add(new long[CHUNK*3]);}put(size++,stamp);
    }
    private void put(int index,Stamp stamp){long[] data=chunks.get(index/CHUNK);int at=index%CHUNK*3;data[at]=stamp.timeUs();data[at+1]=stamp.eventSeq();data[at+2]=stamp.clientTickSeq();}
    public Stamp get(int index){if(closed||index<0||index>=size)throw new IndexOutOfBoundsException(index);long[] data=chunks.get(index/CHUNK);int at=index%CHUNK*3;return new Stamp(data[at],data[at+1],data[at+2]);}
    public Optional<Stamp> next(Stamp selected){int low=0,high=size;while(low<high){int mid=(low+high)>>>1;if(get(mid).compareTo(selected)<=0)low=mid+1;else high=mid;}return low<size?Optional.of(get(low)):Optional.empty();}
    public Optional<Stamp> previous(Stamp selected){int low=0,high=size;while(low<high){int mid=(low+high)>>>1;if(get(mid).compareTo(selected)<0)low=mid+1;else high=mid;}return low>0?Optional.of(get(low-1)):Optional.empty();}
    @Override public void close(){if(closed)return;closed=true;chunks.clear();account.close();}
}
