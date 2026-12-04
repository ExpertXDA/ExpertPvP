package dev.expertpvp.test.p6.shared;

import java.io.BufferedWriter;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Common, bounded probe. This package deliberately has no production references, even in its descriptors. */
public final class ReplayP6Samples {
    public interface Bridge {
        default CompletableFuture<?> configure(UUID self, UUID opponent) { return CompletableFuture.completedFuture(null); }
        default boolean matchReady() { return true; }
        default boolean settled() { return true; }
        default void calibrate(ReplayP6Samples samples) { }
        default void sample(long[] target) { }
        default Map<String,Object> diagnostics() { return Map.of("bridge", "baseline-no-production-api"); }
        default void verify() { }
        default void close() { }
    }
    public static final int CELLS=0, MAX_CELLS=1, EVENTS=2, BLOCKS=3, QUEUE=4, QUEUE_PEAK=5,
        MANAGED=6, MANAGED_PEAK=7, GPU=8, NATIVE=9, RECORDING=10, ANALYTICS=11, OBSERVER=12,
        COLLECTORS=13, METRIC_RUNS=14, PENDING_STORAGE=15, INTERNAL_CAPTURE_NS=16, CAPTURE_GAPS=17,
        WORKER_FRAMES=18, MODULE_CLIENT_TICK=19, NATIVE_HEALTH_READS=20, NATIVE_HANDLES=21;
    public static final List<String> BRIDGE_FIELDS=List.of("cells_copied_total","cells_copied_max","event_changes","block_changes",
        "queue_bytes","queue_peak_bytes","managed_bytes","managed_peak_bytes","gpu_bytes","native_bytes",
        "recording_active","analytics_active","observer_active","collectors","metric_runs","pending_storage",
        "internal_capture_ns","capture_gaps","worker_frames","module_client_tick","native_health_reads","native_handles");
    public static final int MODULE=1, RECORDER=2, OBSERVER_SCOPE=4, TRANSLATOR=8;
    private static final int MAX_FRAMES=1_000_000;
    private static volatile Bridge bridge=new Bridge(){};
    private static ReplayP6Samples active;
    private final Thread owner=Thread.currentThread();
    private final boolean profile;
    private final long expectedDurationNs;
    private final long[] frameMono=new long[MAX_FRAMES], frameWall=new long[MAX_FRAMES], frameRunTick=new long[MAX_FRAMES];
    private final long[][] ticks;
    private final long[][] samples;
    private final long[] markerTimes=new long[512],markerTicks=new long[512];
    private final String[] markerKinds=new String[512];
    private final int[] depth=new int[4];
    private final long[] scopeStart=new long[4], totals=new long[4];
    private int frameCount,tickCount,sampleCount,markerCount;
    private long frameDropped,tickDropped,sampleDropped,previousFrame,globalTick,tickSequence,tickCalls;
    private long warmupStart,warmupEnd,measureStart,measureEnd,lastSample,tickOpenedAt,unbalancedScopes;
    private long sampleCostTotal,sampleCostMax,calibrationNs,calibrationPairs;
    private boolean armed,measuring,frameFinished,tickFinished,calibrating;
    private String failure="";
    private Runnable measurementEnded=()->{};
    private final Map<String,Map<String,Long>> wrapperCalibrations=new LinkedHashMap<>();
    public ReplayP6Samples(int durationSeconds, boolean profile) {
        if(durationSeconds<1||durationSeconds>1800)throw new IllegalArgumentException("P6 duration 1..1800 seconds");
        this.profile=profile;expectedDurationNs=Math.multiplyExact(durationSeconds,1_000_000_000L);
        ticks=new long[8][Math.addExact(Math.multiplyExact(durationSeconds,40),4096)];
        samples=new long[12+BRIDGE_FIELDS.size()][durationSeconds*2+32];
        active=this;
    }
    public static void installBridge(Bridge value){if(value==null)throw new NullPointerException("bridge");bridge=value;}
    public static Bridge bridge(){return bridge;}
    public static ReplayP6Samples active(){return active;}
    public void startWarmup(){owner();warmupStart=System.nanoTime();}
    public long warmupStartNs(){return warmupStart;}
    public void arm(){owner();if(armed||measuring||frameFinished)throw new IllegalStateException("Already armed");warmupEnd=System.nanoTime();armed=true;}
    public void whenMeasurementEnds(Runnable action){owner();measurementEnded=java.util.Objects.requireNonNull(action);}
    public boolean complete(){return frameFinished&&tickFinished;}
    public boolean measuring(){return measuring;}
    public long measurementStartNs(){return measureStart;}
    public long measurementEndNs(){return measureEnd;}
    public long frames(){return frameCount;}
    public String failure(){return failure;}
    private void owner(){if(Thread.currentThread()!=owner)throw new IllegalStateException("P6 sample outside client owner");}
    public static void frame(long now,long runTickNanos){
        ReplayP6Samples a=active;if(a==null||Thread.currentThread()!=a.owner)return;
        if(a.armed){a.armed=false;a.measuring=true;a.measureStart=now;a.previousFrame=now;a.lastSample=now;a.tickOpenedAt=now;a.tickSequence=a.globalTick;a.tickCalls=0;java.util.Arrays.fill(a.totals,0);return;}
        if(!a.measuring)return;
        long delta=now-a.previousFrame;
        if(delta<=0){a.failure="NON_MONOTONIC_FRAME";return;}
        if(a.frameCount<MAX_FRAMES){int i=a.frameCount++;a.frameMono[i]=now;a.frameWall[i]=delta;a.frameRunTick[i]=Math.max(0,runTickNanos);}
        else a.frameDropped++;
        a.previousFrame=now;
        if(now-a.measureStart>=a.expectedDurationNs){a.measureEnd=now;a.measuring=false;a.frameFinished=true;a.measurementEnded.run();}
    }
    /** HEAD of each actual Minecraft.tick, not a 50ms wall-clock approximation. */
    public static void clientTick(){
        ReplayP6Samples a=active;if(a==null||Thread.currentThread()!=a.owner)return;
        long now=System.nanoTime();a.globalTick++;
        if(a.tickOpenedAt!=0)a.sealTick(now);
        if(a.frameFinished){a.tickFinished=true;a.tickOpenedAt=0;return;}
        if(a.measuring){a.tickOpenedAt=now;a.tickSequence=a.globalTick;a.tickCalls=0;java.util.Arrays.fill(a.totals,0);}
    }
    public static void sequence(long sequence){ReplayP6Samples a=active;if(a!=null&&a.tickOpenedAt!=0)a.tickSequence=sequence;}
    public static void mark(String kind,long sequence){ReplayP6Samples a=active;if(a==null||!a.measuring||Thread.currentThread()!=a.owner)return;if(a.markerCount==a.markerTimes.length){a.failure="PROFILE_MARKER_OVERFLOW";return;}int i=a.markerCount++;a.markerTimes[i]=System.nanoTime();a.markerTicks[i]=sequence;a.markerKinds[i]=kind;}
    private void sealTick(long now){
        if(tickCount<ticks[0].length){int i=tickCount++;ticks[0][i]=tickSequence;ticks[1][i]=now;for(int n=0;n<4;n++)ticks[n+2][i]=totals[n];ticks[6][i]=tickCalls;ticks[7][i]=profile?1:0;}
        else tickDropped++;
        for(int value:depth)if(value!=0)unbalancedScopes++;
        tickOpenedAt=0;
    }
    /** Outermost intervals form a union per category; nested callbacks are never added twice. */
    public static int enter(int mask){
        ReplayP6Samples a=active;
        if(a==null||!a.profile||Thread.currentThread()!=a.owner||!a.measuring&&!a.calibrating)return 0;
        long now=System.nanoTime();for(int n=0;n<4;n++)if((mask&(1<<n))!=0&&a.depth[n]++==0)a.scopeStart[n]=now;
        a.tickCalls++;return mask;
    }
    public static void exit(int mask){
        if(mask==0)return;ReplayP6Samples a=active;if(a==null||Thread.currentThread()!=a.owner)return;
        long now=System.nanoTime();for(int n=0;n<4;n++)if((mask&(1<<n))!=0){if(a.depth[n]<=0){a.unbalancedScopes++;continue;}if(--a.depth[n]==0)a.totals[n]+=Math.max(0,now-a.scopeStart[n]);}
    }
    public void calibrate(){
        owner();if(!profile)return;calibrating=true;long started=System.nanoTime();int count=100_000;
        try{for(int i=0;i<count;i++){int mask=enter(MODULE|RECORDER|OBSERVER_SCOPE);exit(mask);}}
        finally{calibrationNs=System.nanoTime()-started;calibrationPairs=count;calibrating=false;java.util.Arrays.fill(totals,0);tickCalls=0;}
    }
    /** Actual QA WrapMethod call shapes, including Operation.call and finally, outside the timed window. */
    public void calibrateWrapped(String shape,Runnable action){
        owner();if(!profile)return;if(measuring||armed||warmupStart!=0)throw new IllegalStateException("Calibration must precede warmup");
        calibrating=true;long began=System.nanoTime();int count=100_000;
        try{for(int i=0;i<count;i++)action.run();}
        finally{long elapsed=System.nanoTime()-began;wrapperCalibrations.put(shape,Map.of("calls",(long)count,"elapsedNs",elapsed,"scopeCalls",tickCalls));calibrating=false;java.util.Arrays.fill(totals,0);tickCalls=0;for(int d:depth)if(d!=0)throw new IllegalStateException("Calibration left open scope");}
    }
    /** One low-frequency primitive row. No filesystem IO, stack dump, or forced GC is performed here. */
    public void sample(long serverTicks,long[] scratch){
        owner();long now=System.nanoTime();if(!measuring||now-lastSample<1_000_000_000L)return;lastSample=now;
        long began=now;
        if(sampleCount>=samples[0].length){sampleDropped++;return;}
        java.util.Arrays.fill(scratch,0);bridge.sample(scratch);int i=sampleCount++;
        Runtime r=Runtime.getRuntime();long gcCount=0,gcTime=0;
        for(var gc:ManagementFactory.getGarbageCollectorMXBeans()){gcCount+=Math.max(0,gc.getCollectionCount());gcTime+=Math.max(0,gc.getCollectionTime());}
        samples[0][i]=now;samples[1][i]=frameCount;samples[2][i]=globalTick;samples[3][i]=serverTicks;
        samples[4][i]=r.totalMemory()-r.freeMemory();samples[5][i]=r.totalMemory();samples[6][i]=gcCount;samples[7][i]=gcTime;
        long writer=0,player=0,summary=0;
        var threads=ManagementFactory.getThreadMXBean();for(var info:threads.getThreadInfo(threads.getAllThreadIds()))if(info!=null){String name=info.getThreadName();if(name.startsWith("ExpertPvP capture writer"))writer++;if(name.equals("ExpertPvP replay player reader"))player++;if(name.equals("ExpertPvP match summary store"))summary++;}
        samples[8][i]=writer;samples[9][i]=player;samples[10][i]=summary;
        for(int n=0;n<BRIDGE_FIELDS.size();n++)samples[12+n][i]=Math.max(0,scratch[n]);
        long cost=System.nanoTime()-began;samples[11][i]=cost;sampleCostTotal+=cost;sampleCostMax=Math.max(sampleCostMax,cost);
    }
    public long probeBytes(){return (long)MAX_FRAMES*3*Long.BYTES+(long)ticks.length*ticks[0].length*Long.BYTES+(long)samples.length*samples[0].length*Long.BYTES+512L*(2*Long.BYTES+8);}
    public Map<String,Object> manifest(){
        Map<String,Object> m=new LinkedHashMap<>();m.put("schemaVersion",1);m.put("warmupStartNs",warmupStart);m.put("warmupEndNs",warmupEnd);
        m.put("measureStartNs",measureStart);m.put("measureEndNs",measureEnd);m.put("expectedDurationNs",expectedDurationNs);
        m.put("frameCount",frameCount);m.put("tickCount",tickCount);m.put("sampleCount",sampleCount);m.put("profile",profile);
        m.put("dropCounts",Map.of("frames",frameDropped,"ticks",tickDropped,"samples",sampleDropped));m.put("unbalancedScopes",unbalancedScopes);
        m.put("probeArrayBytes",probeBytes());m.put("probeOutsideProduction96MiB",true);m.put("forcedGcDuringMeasurement",false);m.put("probeIoDuringMeasurement",false);
        m.put("sampleCostTotalNs",sampleCostTotal);m.put("sampleCostMaxNs",sampleCostMax);m.put("scopeCalibrationPairs",calibrationPairs);m.put("scopeCalibrationElapsedNs",calibrationNs);
        m.put("fullWrapperCalibrations",Map.copyOf(wrapperCalibrations));m.put("calibrationDefinition","Direct enter/exit and real empty QA WrapMethod 0/6-argument call shapes are measured outside warmup. Representative instrumentation costs include the empty body, Operation.call and finally; no calibration is subtracted from measured recorder CPU.");
        m.put("frameDefinition","frame_ns is the monotonic interval between runTick(render=true) RETURN callbacks; run_tick_ns is HEAD-to-RETURN wall duration, not GPU time.");
        m.put("scopeDefinition","Depth-union of instrumented own module/observer/translator/capture methods, on client owner only; sealed at next actual Minecraft.tick HEAD, including callbacks after END. Recorder category is conservative total module cost when recording is selected.");
        m.put("internalCaptureNsIsDiagnosticOnly",true);m.put("lastTickSealedAtNextActualTick",true);m.put("complete",complete());m.put("failure",failure);
        var markers=new java.util.ArrayList<Map<String,Object>>();for(int i=0;i<markerCount;i++)markers.add(Map.of("atNs",markerTimes[i],"kind",markerKinds[i],"clientTickSeq",markerTicks[i]));m.put("markers",markers);
        return m;
    }
    public void write(Path out,String run,String variant,int cycle,int order)throws IOException{
        if(!complete())throw new IOException("P6 measurement not complete");
        Files.createDirectories(out);
        try(BufferedWriter w=Files.newBufferedWriter(out.resolve("frames.csv"))){w.write("run_id,variant,cycle,order,frame_index,monotonic_ns,frame_ns,run_tick_ns\n");for(int i=0;i<frameCount;i++)w.write(run+","+variant+","+cycle+","+order+","+i+","+frameMono[i]+","+frameWall[i]+","+frameRunTick[i]+"\n");}
        try(BufferedWriter w=Files.newBufferedWriter(out.resolve("ticks.csv"))){w.write("tick_index,client_tick_seq,monotonic_ns,module_ns,recorder_ns,observer_ns,translator_ns,scope_calls,profile_enabled,partial\n");for(int i=0;i<tickCount;i++){w.write(i+"");for(int n=0;n<8;n++)w.write(","+ticks[n][i]);w.write(","+(i==0||i==tickCount-1?1:0)+"\n");}}
        try(BufferedWriter w=Files.newBufferedWriter(out.resolve("samples.csv"))){w.write("sample_index,monotonic_ns,frames,client_ticks,server_ticks,used_heap_bytes,committed_heap_bytes,gc_count,gc_ms,writer_threads,player_threads,summary_threads,sample_cost_ns,"+String.join(",",BRIDGE_FIELDS)+"\n");for(int i=0;i<sampleCount;i++){w.write(i+"");for(long[] row:samples)w.write(","+row[i]);w.write("\n");}}
    }
    public void verify(){if(!complete()||frameCount==0||frameDropped+tickDropped+sampleDropped+unbalancedScopes!=0||!failure.isEmpty())throw new AssertionError("P6 probe incomplete/overflow/unbalanced: "+manifest());}
    public static void detach(){active=null;}
}
