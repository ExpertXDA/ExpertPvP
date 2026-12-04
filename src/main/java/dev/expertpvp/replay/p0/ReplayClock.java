package dev.expertpvp.replay.p0;

/** Monotonic clock for replay playback. */
public final class ReplayClock {
    public static final long DURATION_US=12_000_000L;
    private long timeUs,lastNanos;
    private boolean paused;
    private double speed=1;
    public long timeUs(){return timeUs;}
    public boolean paused(){return paused;}
    public double speed(){return speed;}
    public void advance(long nowNanos){
        if(lastNanos!=0&&!paused){
            long elapsed=Math.max(0,nowNanos-lastNanos);
            timeUs=(timeUs+(long)(elapsed/1000.0*speed))%DURATION_US;
        }
        lastNanos=nowNanos;
    }
    public void seekUs(long target){timeUs=Math.clamp(target,0,DURATION_US);lastNanos=0;}
    public void setPaused(boolean value){paused=value;lastNanos=0;}
    public void setSpeed(double value){
        if(!Double.isFinite(value)||value<.1||value>4)throw new IllegalArgumentException("Replay speed outside 0.1..4");
        speed=value;lastNanos=0;
    }
}
