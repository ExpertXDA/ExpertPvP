package dev.expertpvp.test;

import dev.expertpvp.config.ConfigManager;
import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.replay.model.EprjModel.Stamp;
import dev.expertpvp.screens.ReplayPlayerScreen;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Screenshot;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Repeated frame measurements and framebuffer captures from a fixed synthetic replay. */
final class ReplayLookProbe {
    private ReplayLookProbe() { }

    static void run(ClientGameTestContext ctx, ExpertPvPClient app, Path out) {
        try {
            Files.createDirectories(out);
            String arenaPath=System.getProperty("expertpvp.arenaPath");
            Path file;
            Stamp stamp;
            if(arenaPath==null){
                var fixture=ReplayP4SyntheticRecording.write(out.resolve("look-input"),false);
                file=fixture.file();
                stamp=fixture.anchors().get(1_000_000L);
            }else{
                file=Path.of(arenaPath);
                stamp=new Stamp(22_100_000L,Long.MAX_VALUE,Long.MAX_VALUE);
            }
            ctx.runOnClient(mc->{
                app.config().get().musicEnabled=false;
                mc.getWindow().setWindowed(1280,720);
                mc.options.guiScale().set(2);
                mc.options.enableVsync().set(false);
                mc.options.framerateLimit().set(260);
                mc.options.renderDistance().set(5);
                mc.resizeDisplay();
            });
            try(var world=ctx.worldBuilder().create()) {
                world.getClientWorld().waitForChunksRender();
                var screen=ctx.computeOnClient(mc->{
                    var player=new ReplayPlayerScreen(null,app,file,stamp);
                    mc.setScreen(player);
                    return player;
                });
                ctx.waitFor(mc->{
                    if(screen.geometry()==null||screen.viewport()==null)return false;
                    var geometry=screen.geometry().diagnostics();
                    var viewport=screen.viewport().diagnosticSnapshot();
                    return geometry.pendingCells()==0&&geometry.nativeBlockQuads()>(arenaPath==null?100:10_000)
                        &&geometry.actors().itemQuads()>0&&viewport.texturedDrawCalls()>0&&viewport.pendingStaticUploads()==0
                        &&viewport.atlasSnapshots().size()==2&&viewport.lastError().isEmpty();
                },1200);
                ctx.waitTicks(24);
                snapshot(ctx,screen,out.resolve("look-replay.png"));
                var before=ctx.computeOnClient(mc->screen.viewport().diagnosticSnapshot());
                var samples=new ArrayList<Long>();
                long[] last={0};
                ctx.runOnClient(mc->ScreenEvents.afterRender(screen).register((shown,g,x,y,delta)->{
                    long now=System.nanoTime();
                    if(last[0]>0 && samples.size()<8000)samples.add(now-last[0]);
                    last[0]=now;
                }));
                List<Map<String,Object>> intervals=new ArrayList<>();
                for(int trial=0;trial<3;trial++){
                    ctx.runOnClient(mc->{samples.clear();last[0]=0;});
                    ctx.waitTicks(120);
                    intervals.add(ctx.computeOnClient(mc->{
                        var sorted=samples.stream().mapToLong(Long::longValue).sorted().toArray();
                        if(sorted.length<100)throw new AssertionError("Too few viewport frames");
                        return Map.of("frames",sorted.length,"p50Ms",sorted[sorted.length/2]/1e6,
                            "p95Ms",sorted[sorted.length*95/100]/1e6);
                    }));
                }
                var result=ctx.computeOnClient(mc->{
                    var gpu=screen.viewport().diagnosticSnapshot();
                    var data=new LinkedHashMap<String,Object>();
                    data.put("fixture",arenaPath==null?"synthetic":"local arena");
                    data.put("frameIntervals",intervals);
                    data.put("drawsPerFrame",(double)(gpu.texturedDrawCalls()-before.texturedDrawCalls())/(gpu.frames()-before.frames()));
                    data.put("renderer",com.mojang.blaze3d.systems.RenderSystem.getDevice().getRenderer());
                    data.put("geometry",screen.geometry().diagnostics());
                    data.put("viewport",gpu);
                    data.put("camera",screen.cameraSnapshot());
                    return data;
                });
                Files.writeString(out.resolve("look-results.json"),ConfigManager.JSON.toJson(result));
                ctx.runOnClient(mc->screen.mouseScrolled(0,0,0,10));
                ctx.waitTicks(3);
                snapshot(ctx,screen,out.resolve("look-zoom.png"));
                ctx.runOnClient(mc->screen.onClose());
                ctx.waitFor(mc->screen.resourcesReleased(),300);
            }
        } catch(Exception failure) {
            throw new RuntimeException(failure);
        }
    }

    private static void snapshot(ClientGameTestContext ctx,ReplayPlayerScreen screen,Path path)throws Exception{
        var saved=new CompletableFuture<Void>();
        ctx.runOnClient(mc->Screenshot.takeScreenshot(screen.viewport().ownTarget(),image->{
            try(image){image.writeToFile(path);saved.complete(null);}
            catch(Exception failure){saved.completeExceptionally(failure);}
        }));
        ctx.waitFor(mc->saved.isDone(),200);
        saved.get(1,TimeUnit.SECONDS);
    }
}
