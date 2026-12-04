package dev.expertpvp.replay.storage;

import static dev.expertpvp.replay.model.EprjModel.MAX_FRAME_BYTES;

/** Cumulative CPU/allocation admission shared by every decode pass in one replay operation. */
public final class EprjDecodeBudget {
    private static final long MAX_COMPRESSION_RATIO=128;
    private static final long COMPRESSION_SLACK=8L*MAX_FRAME_BYTES;
    private final long decodedLimit,workLimit;
    private long decodedBytes,workBytes,compressedStoredBytes,compressedDecodedBytes;

    public EprjDecodeBudget(long decodedLimit,long workLimit){
        if(decodedLimit<0||workLimit<decodedLimit)throw new IllegalArgumentException("Invalid EPRJ decode budget");
        this.decodedLimit=decodedLimit;this.workLimit=workLimit;
    }
    public static EprjDecodeBudget forReader(EprjLimits limits){
        return new EprjDecodeBudget(limits.maxFileBytes(),twice(limits.maxFileBytes()));
    }
    public static EprjDecodeBudget forOperation(long admittedBytes){
        if(admittedBytes<0)throw new IllegalArgumentException("Invalid EPRJ operation admission");
        return new EprjDecodeBudget(admittedBytes,twice(admittedBytes));
    }
    private static long twice(long value){return value>Long.MAX_VALUE/2?Long.MAX_VALUE:value*2;}

    /** Charge before allocation/inflation; rejected charges never mutate the ledger. */
    synchronized void charge(int stored,int decoded,boolean compressed)throws EprjException{
        if(stored<0||decoded<0)throw new EprjException("DECODE_LIMIT","Negative decode work");
        long nextDecoded=add(decodedBytes,decoded,"Cumulative decoded-byte budget exceeded");
        long frameWork=compressed?add(stored,decoded,"Frame decode-work budget exceeded"):decoded;
        long nextWork=add(workBytes,frameWork,"Cumulative decode-work budget exceeded");
        if(nextDecoded>decodedLimit||nextWork>workLimit)throw new EprjException("DECODE_LIMIT","Replay exceeds cumulative decode-work policy");
        long nextStored=compressed?add(compressedStoredBytes,stored,"Compressed-byte accounting overflow"):compressedStoredBytes;
        long nextCompressedDecoded=compressed?add(compressedDecodedBytes,decoded,"Inflated-byte accounting overflow"):compressedDecodedBytes;
        if(compressed){
            long ratioBytes=nextStored>Long.MAX_VALUE/MAX_COMPRESSION_RATIO?Long.MAX_VALUE:nextStored*MAX_COMPRESSION_RATIO;
            long allowed=ratioBytes>Long.MAX_VALUE-COMPRESSION_SLACK?Long.MAX_VALUE:ratioBytes+COMPRESSION_SLACK;
            if(nextCompressedDecoded>allowed)throw new EprjException("COMPRESSION_RATIO","Replay exceeds aggregate compression-ratio policy");
        }
        decodedBytes=nextDecoded;workBytes=nextWork;compressedStoredBytes=nextStored;compressedDecodedBytes=nextCompressedDecoded;
    }
    private static long add(long current,long additional,String detail)throws EprjException{
        if(additional<0||current>Long.MAX_VALUE-additional)throw new EprjException("DECODE_LIMIT",detail);
        return current+additional;
    }
    public synchronized long decodedBytes(){return decodedBytes;}
    public synchronized long workBytes(){return workBytes;}
    public synchronized long compressedStoredBytes(){return compressedStoredBytes;}
    public synchronized long compressedDecodedBytes(){return compressedDecodedBytes;}
}
