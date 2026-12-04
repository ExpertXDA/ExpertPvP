package dev.expertpvp.test;

/** Test-only exact tracker-write observer. Benchmark common/candidate jars do not include this helper/mixin. */
public final class ReplayP6ResourceProbe {
    public record Snapshot(long gpuPeak,long stagingPeak,long gpuCurrent,long stagingCurrent,long gpuWrites,long stagingWrites,boolean invalid){}
    private static boolean enabled,invalid;private static Thread owner;private static long gpuPeak,stagingPeak,gpuCurrent,stagingCurrent,gpuWrites,stagingWrites;
    private ReplayP6ResourceProbe(){}
    public static void begin(){owner=Thread.currentThread();enabled=true;invalid=false;gpuPeak=stagingPeak=gpuCurrent=stagingCurrent=gpuWrites=stagingWrites=0;}
    public static void gpu(long value){if(!enabled)return;invalid|=Thread.currentThread()!=owner||value<0;gpuCurrent=value;gpuPeak=Math.max(gpuPeak,value);gpuWrites++;}
    public static void staging(long value){if(!enabled)return;invalid|=Thread.currentThread()!=owner||value<0;stagingCurrent=value;stagingPeak=Math.max(stagingPeak,value);stagingWrites++;}
    public static Snapshot snapshot(){return new Snapshot(gpuPeak,stagingPeak,gpuCurrent,stagingCurrent,gpuWrites,stagingWrites,invalid);}
    public static void stop(){enabled=false;owner=null;}
}
