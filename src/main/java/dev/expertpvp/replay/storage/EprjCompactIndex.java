package dev.expertpvp.replay.storage;

import java.util.*;

/** Chunked primitive locators; no frame/event payload is retained. Admission precedes each chunk allocation. */
public final class EprjCompactIndex {
    public record FrameMeta(long offset,int encodedLength,int rawType,int crc32c){}
    static final int CHUNK=1024;
    static final class Ledger implements AutoCloseable {
        final ByteBudget budget;final long cap;long used;
        final ArrayList<ByteBudget.Reservation> allocations=new ArrayList<>();
        Ledger(ByteBudget budget,long cap){this.budget=budget;this.cap=cap;}
        void reserve(long bytes)throws EprjException{
            if(bytes<0||bytes>cap-used)throw new EprjException("MEMORY_LIMIT","Compact metadata cap");
            var reservation=budget.reserve(bytes);allocations.add(reservation);used+=bytes;
        }
        public void close(){for(var allocation:allocations)allocation.close();allocations.clear();allocations.trimToSize();used=0;}
    }
    static final class LongRows {
        private final Ledger ledger;private final List<long[]> rows=new ArrayList<>();private int size;
        LongRows(Ledger ledger){this.ledger=ledger;}
        int size(){return size;}
        void add(long key,long a,long b,long c)throws EprjException{
            if(size>0&&key<=get(size-1,0))throw new EprjException("REFERENCES","Non-increasing compact id");
            if(size%CHUNK==0){ledger.reserve(CHUNK*32L+64);rows.add(new long[CHUNK*4]);}
            long[] chunk=rows.get(size/CHUNK);int offset=size%CHUNK*4;
            chunk[offset]=key;chunk[offset+1]=a;chunk[offset+2]=b;chunk[offset+3]=c;size++;
        }
        long get(int index,int column){if(index<0||index>=size)throw new IndexOutOfBoundsException();return rows.get(index/CHUNK)[index%CHUNK*4+column];}
        int find(long key){int lo=0,hi=size-1;while(lo<=hi){int mid=(lo+hi)>>>1;long n=get(mid,0);if(n==key)return mid;if(n<key)lo=mid+1;else hi=mid-1;}return -1;}
        void clear(){rows.clear();size=0;}
    }
    private final Ledger ledger;
    private final List<long[]> offsets=new ArrayList<>();
    private final List<int[]> lengths=new ArrayList<>(),crcs=new ArrayList<>();
    private final List<char[]> types=new ArrayList<>();
    private int size;
    EprjCompactIndex(Ledger ledger){this.ledger=ledger;}
    void add(long offset,int length,int rawType,int crc)throws EprjException{
        if(size%CHUNK==0){ledger.reserve(CHUNK*18L+256);offsets.add(new long[CHUNK]);lengths.add(new int[CHUNK]);crcs.add(new int[CHUNK]);types.add(new char[CHUNK]);}
        int chunk=size/CHUNK,at=size%CHUNK;offsets.get(chunk)[at]=offset;lengths.get(chunk)[at]=length;types.get(chunk)[at]=(char)rawType;crcs.get(chunk)[at]=crc;size++;
    }
    public int size(){return size;}
    public FrameMeta get(int index){
        if(index<0||index>=size)throw new IndexOutOfBoundsException();int chunk=index/CHUNK,at=index%CHUNK;
        return new FrameMeta(offsets.get(chunk)[at],lengths.get(chunk)[at],types.get(chunk)[at],crcs.get(chunk)[at]);
    }
    public int findOffset(long offset){int lo=0,hi=size-1;while(lo<=hi){int mid=(lo+hi)>>>1;long value=get(mid).offset();if(value==offset)return mid;if(value<offset)lo=mid+1;else hi=mid-1;}return -1;}
    public List<FrameMeta> view(){return Collections.unmodifiableList(new AbstractList<>(){public FrameMeta get(int index){return EprjCompactIndex.this.get(index);}public int size(){return EprjCompactIndex.this.size;}});}
    public long metadataBytes(){return ledger.used;}
    void clear(){offsets.clear();lengths.clear();crcs.clear();types.clear();size=0;}
}
