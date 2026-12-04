package dev.expertpvp.test;

import com.google.gson.GsonBuilder;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.InactivityFpsLimit;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.*;

/** Isolated fixed-scene QA, also loads without ExpertPvP for the actual A/B baseline. */
public final class PerformanceProbeClient implements ClientModInitializer {
    private final Path out=Path.of(System.getProperty("expertpvp.evidence","evidence"));
    private final int seconds=Integer.getInteger("expertpvp.probeSeconds",60);
    private final int warmupSeconds=Integer.getInteger("expertpvp.probeWarmupSeconds",60);
    private long loaded,start,lastSample;
    private int lastGcMinute;
    private int fpsStage;
    private final Map<String,Object> fpsValidation=new LinkedHashMap<>();
    private boolean sceneCaptured;
    private int movieScheduled;
    private final List<Map<String,Object>> movieFrames=new ArrayList<>();
    private final List<Map<String,Object>> samples=new ArrayList<>();
    public static long frames,totalNanos,maxNanos;
    public static boolean measuring;
    public static void frame(long nanos){if(measuring){frames++;totalNanos+=nanos;maxNanos=Math.max(maxNanos,nanos);FramePacingStats.frame(nanos);}}
    @Override public void onInitializeClient(){
        if(!Boolean.getBoolean("expertpvp.performanceProbe"))return;
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }
    private void tick(Minecraft mc){
        if(mc.player==null||mc.level==null||mc.getOverlay()!=null)return;
        long now=System.nanoTime();
        if(loaded==0){
            loaded=now;
            mc.options.guiScale().set(2);mc.getWindow().setWindowed(1280,720);
            mc.options.enableVsync().set(false);mc.options.framerateLimit().set(Integer.getInteger("expertpvp.probeFps",260));
            mc.options.inactivityFpsLimit().set(InactivityFpsLimit.MINIMIZED);
            mc.options.renderDistance().set(5);mc.options.simulationDistance().set(5);mc.options.pauseOnLostFocus=false;
            mc.player.setYRot(0);mc.player.setXRot(0);mc.resizeDisplay();
            return;
        }
        if(now-loaded<warmupSeconds*1_000_000_000L){
            if(Boolean.getBoolean("expertpvp.probeVideo")&&now-loaded>21_000_000_000L&&movieScheduled<48){
                int index=movieScheduled++;long captureBegin=System.nanoTime();
                try{Files.createDirectories(out.resolve("video-frames"));}
                catch(java.io.IOException ex){throw new java.io.UncheckedIOException(ex);}
                net.minecraft.client.Screenshot.takeScreenshot(mc.getMainRenderTarget(),image->{
                    try(image){
                        String name=String.format(Locale.ROOT,"video-frames/frame-%03d.png",index);
                        image.writeToFile(out.resolve(name));
                        movieFrames.add(Map.of("index",index,"file",name,"captureBeginMonotonicNs",captureBegin,
                            "captureEndMonotonicNs",System.nanoTime()));
                        write("video-frame-times.json",movieFrames);
                    }catch(java.io.IOException ex){throw new java.io.UncheckedIOException(ex);}
                });
            }
            if(Boolean.getBoolean("expertpvp.validateFps")&&FabricLoader.getInstance().isModLoaded("expertpvp"))validateFps(mc,(now-loaded)/1e9);
            if(!sceneCaptured&&now-loaded>20_000_000_000L){
                sceneCaptured=true;
                try{
                    Files.createDirectories(out);
                    Map<String,Object> scene=new LinkedHashMap<>();
                    scene.put("screen",mc.screen==null?"game":mc.screen.getClass().getName());
                    scene.put("hideGui",mc.options.hideGui);scene.put("windowActive",mc.isWindowActive());
                    scene.put("withExpertPvP",FabricLoader.getInstance().isModLoaded("expertpvp"));
                    if(FabricLoader.getInstance().isModLoaded("expertpvp")){
                        var app=dev.expertpvp.core.ExpertPvPClient.instance();
                        scene.put("healthRendered",app.hud().isRendered("health"));scene.put("keystrokesRendered",app.hud().isRendered("keystrokes"));
                        scene.put("hudCpuMicros",app.hud().averageRenderMicros());
                        if(mc.screen!=null||mc.options.hideGui||!app.hud().isRendered("health"))throw new IllegalStateException("HUD not visible in benchmark");
                    }
                    write("scene.json",scene);
                    net.minecraft.client.Screenshot.takeScreenshot(mc.getMainRenderTarget(),image->{
                        try(image){image.writeToFile(out.resolve("scene.png"));}catch(java.io.IOException ex){throw new java.io.UncheckedIOException(ex);}
                    });
                }catch(java.io.IOException ex){throw new java.io.UncheckedIOException(ex);}
            }
            return;
        }
        try{
            Files.createDirectories(out);
            if(start==0){
                System.gc();FramePacingStats.begin();start=now;frames=totalNanos=maxNanos=0;measuring=true;
                Files.writeString(out.resolve("started"),"measuring after "+warmupSeconds+"-second warmup");
            }
            long elapsed=now-start;
            if(seconds>=1800&&elapsed/60_000_000_000L>lastGcMinute){
                lastGcMinute=(int)(elapsed/60_000_000_000L);System.gc();
                Map<String,Object> checkpoint=new LinkedHashMap<>();checkpoint.put("minute",lastGcMinute);
                checkpoint.put("postGcHeapBytes",Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory());
                write(String.format(Locale.ROOT,"heap-%02d.json",lastGcMinute),checkpoint);
            }
            if(now-lastSample>=5_000_000_000L){
                lastSample=now;
                var runtime=Runtime.getRuntime();Map<String,Object> row=new LinkedHashMap<>();
                row.put("seconds",elapsed/1e9);row.put("fps",mc.getFps());row.put("frames",frames);
                row.put("usedHeapBytes",runtime.totalMemory()-runtime.freeMemory());
                row.put("committedHeapBytes",runtime.totalMemory());row.put("windowActive",mc.isWindowActive());
                row.put("gcCount",ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(b->Math.max(0,b.getCollectionCount())).sum());
                samples.add(row);write("samples.json",samples);
            }
            if(elapsed>=seconds*1_000_000_000L){
                measuring=false;
                System.gc();
                Map<String,Object> result=new LinkedHashMap<>();
                result.put("withExpertPvP",FabricLoader.getInstance().isModLoaded("expertpvp"));
                result.put("warmupSeconds",warmupSeconds);
                result.put("durationSeconds",elapsed/1e9);result.put("frames",frames);
                result.put("averageFps",frames/(elapsed/1e9));result.put("averageFrameMillis",totalNanos/(frames*1_000_000d));
                result.put("maxFrameMillis",maxNanos/1_000_000d);
                var runtime=Runtime.getRuntime();result.put("postGcHeapBytes",runtime.totalMemory()-runtime.freeMemory());
                result.put("java",System.getProperty("java.runtime.version"));result.put("os",System.getProperty("os.name"));
                result.put("scene","Same copied superflat save, fixed view, 1280x720, GUI 2, render/simulation 5, VSync off, FPS limit "+Integer.getInteger("expertpvp.probeFps",260)+" (260 means unlimited), no other optimization mods");
                result.put("framePacing",FramePacingStats.finish(out.resolve("frames.csv")));
                if(Boolean.getBoolean("expertpvp.probeVideo")){
                    result.put("videoFramesCaptured",movieFrames.size());
                    if(movieFrames.size()!=48)throw new IllegalStateException("Incomplete baseline video capture");
                }
                write("result.json",result);mc.stop();
            }
        }catch(Exception ex){throw new IllegalStateException("QA probe could not write evidence",ex);}
    }
    private void validateFps(Minecraft mc,double warmSeconds){
        var app=dev.expertpvp.core.ExpertPvPClient.instance();
        if(fpsStage==0&&warmSeconds>5){app.config().get().smoothFps=false;mc.options.framerateLimit().set(30);fpsStage++;}
        if(fpsStage==1&&warmSeconds>10){
            fpsValidation.put("limit30",Map.of("minecraftFps",mc.getFps(),"hudFps",app.state().fps));
            mc.options.framerateLimit().set(120);fpsStage++;
        }
        if(fpsStage==2&&warmSeconds>15){
            fpsValidation.put("limit120",Map.of("minecraftFps",mc.getFps(),"hudFps",app.state().fps));
            boolean valid=mc.getFps()>=100&&app.state().fps>=100&&Math.abs(app.state().fps-mc.getFps())<=3;
            @SuppressWarnings("unchecked") var low=(Map<String,Integer>)fpsValidation.get("limit30");
            valid&=low.get("minecraftFps")>=25&&low.get("minecraftFps")<=35&&Math.abs(low.get("hudFps")-low.get("minecraftFps"))<=3;
            fpsValidation.put("status",valid?"PASS":"FAIL");
            fpsValidation.put("scope","Real frame-limit change during warmup, smoothing disabled; restored before measurement");
            try{Files.createDirectories(out);write("fps-validation.json",fpsValidation);}catch(java.io.IOException ex){throw new java.io.UncheckedIOException(ex);}
            app.config().get().smoothFps=true;mc.options.framerateLimit().set(Integer.getInteger("expertpvp.probeFps",260));fpsStage++;
        }
    }
    private void write(String file,Object value)throws java.io.IOException{
        Files.writeString(out.resolve(file),new GsonBuilder().setPrettyPrinting().create().toJson(value));
    }
}
