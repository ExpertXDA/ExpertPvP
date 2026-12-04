package dev.expertpvp.replay.player;

/** Independent bounded player clock. Units are microseconds; no Minecraft timer or server tick is consulted. */
public final class PlaybackClock {
    private long start,end,time,lastNanos,fraction;
    private boolean anchored,paused=true;
    private int speedQ=1000;
    public void range(long firstUs,long lastUs){if(firstUs<0||lastUs<firstUs)throw new IllegalArgumentException("Playback range");start=firstUs;end=lastUs;seek(firstUs);}
    public long timeUs(){return time;}public long startUs(){return start;}public long endUs(){return end;}
    public boolean paused(){return paused;}public double speed(){return speedQ/1000d;}
    public void seek(long targetUs){time=Math.clamp(targetUs,start,end);fraction=0;anchored=false;}
    public void paused(boolean value){paused=value;anchored=false;}
    public void speed(double value){if(!Double.isFinite(value)||value<.1||value>4)throw new IllegalArgumentException("Playback speed");speedQ=(int)Math.round(value*1000);anchored=false;}
    public void advance(long monotonicNanos){
        if(monotonicNanos<0)throw new IllegalArgumentException("Negative monotonic clock");
        if(anchored&&monotonicNanos<lastNanos)throw new IllegalArgumentException("Playback clock moved backwards");
        if(anchored&&!paused){long elapsed=monotonicNanos-lastNanos,scaledRemainder=(elapsed%1_000_000)*speedQ+fraction;
            long micros=(elapsed/1_000_000)*speedQ+scaledRemainder/1_000_000,remaining=end-time;
            if(micros>=remaining){time=end;fraction=0;paused=true;}
            else{time+=micros;fraction=scaledRemainder%1_000_000;}}
        lastNanos=monotonicNanos;anchored=true;
    }
}
