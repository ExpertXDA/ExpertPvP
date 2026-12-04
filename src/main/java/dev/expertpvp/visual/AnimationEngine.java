package dev.expertpvp.visual;

public final class AnimationEngine {
    private AnimationEngine() { }
    public static float approach(float value, float target, double deltaSeconds, double duration, boolean enabled) {
        enabled&=ThemeManager.motionAllowed();duration=ThemeManager.duration(duration);if(duration<=0)return target;
        if (!enabled || Math.abs(value - target) < .001) return target;
        return value + (target - value) * (float)(1 - Math.exp(-Math.min(.1, Math.max(0, deltaSeconds)) * 4.6 / duration));
    }

    public static float easeOut(float t) { t = Math.clamp(t,0,1);float f=1-t;return 1-f*f*f; }

    /** One bounded, interruptible track. Retargeting samples the current value, never queues jobs. */
    public static final class Channel {
        private float from,target,value;
        private long started;
        private double seconds;
        private boolean initialized;
        public float update(float next,long now,double duration,boolean enabled) {
            enabled&=ThemeManager.motionAllowed();duration=ThemeManager.duration(duration);
            if(!initialized||!enabled||duration<=0){initialized=true;from=target=value=next;started=now;return value;}
            sample(now);
            if(next!=target){from=value;target=next;started=now;seconds=duration;}
            return sample(now);
        }
        private float sample(long now){
            float progress=seconds<=0?1:(float)((now-started)/(seconds*1e9));
            value=from+(target-from)*ThemeManager.easing(progress);return value;
        }
        public void reset(float value){this.from=this.target=this.value=value;initialized=true;started=0;seconds=0;}
    }
}
