package dev.expertpvp.replay.storage;

import dev.expertpvp.replay.model.EprjModel;

/** Admission policy, never permission to allocate every maximum simultaneously. */
public record EprjLimits(long maxFileBytes,long managedBytes,long decodedCacheBytes,long indexBytes,int maxFrames) {
    public static final EprjLimits DEFAULT=new EprjLimits(512L*1024*1024,96L*1024*1024,16L*1024*1024,32L*1024*1024,EprjModel.MAX_FRAMES);
    public EprjLimits {
        if(maxFileBytes<64||maxFileBytes>EprjModel.MAX_FILE_BYTES||managedBytes<4L*1024*1024||managedBytes>96L*1024*1024
            ||decodedCacheBytes<0||indexBytes<0||decodedCacheBytes>managedBytes||indexBytes>managedBytes-decodedCacheBytes
            ||maxFrames<1||maxFrames>EprjModel.MAX_FRAMES)
            throw new IllegalArgumentException("Invalid EPRJ admission policy");
    }
    public static EprjLimits defaults(){return DEFAULT;}
    public EprjLimits withMaxFileBytes(long bytes){return new EprjLimits(bytes,managedBytes,decodedCacheBytes,indexBytes,maxFrames);}
}
