package dev.expertpvp.replay.playback;

/** Independent bounded monotonic playback clock; fractional microseconds survive frame partitioning. */
public final class PlaybackClock {
    private static final long RATE_SCALE=1_000_000,DIVISOR=1_000_000_000;
    private final long durationUs;
    private long cursorUs,fraction,lastNanos,speedUnits=RATE_SCALE;
    private boolean anchored,paused;
    public PlaybackClock(long durationUs){if(durationUs<0)throw new IllegalArgumentException("Negative duration");this.durationUs=durationUs;}
    public long timeUs(){return cursorUs;}
    public long durationUs(){return durationUs;}
    public boolean paused(){return paused;}
    public double speed(){return speedUnits/(double)RATE_SCALE;}
    public void advance(long monotonicNanos){
        if(!anchored){lastNanos=monotonicNanos;anchored=true;return;}
        if(monotonicNanos<lastNanos)throw new IllegalArgumentException("Monotonic source moved backwards");
        long elapsed=monotonicNanos-lastNanos;
        if(elapsed<0)throw new IllegalArgumentException("Monotonic delta overflow");lastNanos=monotonicNanos;
        if(paused)return;
        long fractionalNumerator=(elapsed%DIVISOR)*speedUnits+fraction;
        long amount=(elapsed/DIVISOR)*speedUnits+fractionalNumerator/DIVISOR;
        fraction=fractionalNumerator%DIVISOR;
        if(amount>=durationUs-cursorUs){cursorUs=durationUs;paused=true;fraction=0;}else cursorUs+=amount;
    }
    public void setPaused(boolean value){paused=value;anchored=false;}
    public void setSpeed(double value){
        if(!Double.isFinite(value)||value<.1||value>4)throw new IllegalArgumentException("Speed outside 0.1..4");
        speedUnits=Math.round(value*RATE_SCALE);anchored=false;
    }
    public void seekUs(long target){cursorUs=Math.clamp(target,0,durationUs);fraction=0;anchored=false;}
    public void stepUs(long amount){
        if(amount>=0)cursorUs+=Math.min(amount,durationUs-cursorUs);
        else cursorUs=amount==Long.MIN_VALUE?0:Math.max(0,cursorUs-(-amount));
        fraction=0;anchored=false;paused=true;
    }
}
