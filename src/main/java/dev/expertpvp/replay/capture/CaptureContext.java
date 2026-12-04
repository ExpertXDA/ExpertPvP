package dev.expertpvp.replay.capture;

/** Immutable owned clock/origin identity; never a world, player, chunk or timer reference. */
public record CaptureContext(long epochId,String dimensionKey,long originX,long originY,long originZ,
                             long timeUs,long eventSeq,long clientTickSeq,Long roundId){
    public static final CaptureContext DISABLED=new CaptureContext(0,"",0,0,0,0,0,0,null);
}
