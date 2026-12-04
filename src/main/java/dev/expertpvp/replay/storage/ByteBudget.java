package dev.expertpvp.replay.storage;

/** Explicit owned-buffer reservations shared by bounded core components. */
public final class ByteBudget {
    private final long limit;
    private long used,peak;
    public ByteBudget(long limit){if(limit<0)throw new IllegalArgumentException("limit");this.limit=limit;}
    public synchronized Reservation reserve(long bytes)throws EprjException{
        if(bytes<0||bytes>limit-used)throw new EprjException("MEMORY_LIMIT","Cannot reserve "+bytes+" bytes ("+used+"/"+limit+")");
        used+=bytes;peak=Math.max(peak,used);return new Reservation(bytes);
    }
    public synchronized long used(){return used;} public synchronized long peak(){return peak;} public long limit(){return limit;}
    public Account account(){return new Account();}
    /** A growing admission owner used by one decoded frame/lease, released exactly once. */
    public final class Account implements AutoCloseable {
        private long bytes;private boolean closed;
        private Account(){}
        public void grow(long additional)throws EprjException{synchronized(ByteBudget.this){
            if(closed)throw new EprjException("BUDGET_CLOSED","Cannot grow closed account");
            if(additional<0||additional>limit-used)throw new EprjException("MEMORY_LIMIT","Decoded admission exceeds shared budget");
            used+=additional;bytes+=additional;peak=Math.max(peak,used);
        }}
        public long bytes(){synchronized(ByteBudget.this){return bytes;}}
        @Override public void close(){synchronized(ByteBudget.this){if(!closed){closed=true;used-=bytes;}}}
    }
    public final class Reservation implements AutoCloseable {
        private final long bytes;private boolean closed;
        private Reservation(long bytes){this.bytes=bytes;}
        public long bytes(){return bytes;}
        @Override public void close(){synchronized(ByteBudget.this){if(!closed){closed=true;used-=bytes;}}}
    }
}
