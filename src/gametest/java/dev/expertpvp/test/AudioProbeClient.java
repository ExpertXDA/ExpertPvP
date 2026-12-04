package dev.expertpvp.test;

import dev.expertpvp.config.ConfigManager;
import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.duel.DuelDetector;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundSource;
import org.lwjgl.glfw.GLFW;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/** QA sidecar only. Native window / audio probe, without Fabric gametest window hooks. */
public final class AudioProbeClient implements ClientModInitializer {
    private final Path out=Path.of(System.getProperty("expertpvp.evidence","evidence"));
    private final List<Map<String,Object>> events=new ArrayList<>();
    private long readyAt,start;
    private int stage;
    private String pending;
    private long pendingAt;
    @Override public void onInitializeClient(){
        if(!Boolean.getBoolean("expertpvp.audioProbe"))return;
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }
    private void tick(Minecraft mc){
        try{
            if(mc.getOverlay()!=null)return;
            long now=System.nanoTime();
            if(readyAt==0){
                Files.createDirectories(out);
                mc.options.pauseOnLostFocus=false;
                mc.options.inactivityFpsLimit().set(net.minecraft.client.InactivityFpsLimit.AFK);
                for(var source:SoundSource.values())mc.options.getSoundSourceOptionInstance(source).set(source==SoundSource.MASTER?1d:0d);
                ExpertPvPClient.instance().config().get().duelEnabled=true;
                ExpertPvPClient.instance().config().get().duelVolume=0;
                mc.getWindow().setWindowed(960,540);
                readyAt=now;return;
            }
            if(now-readyAt<2_000_000_000L)return;
            if(start==0){
                Files.writeString(out.resolve("audio-ready"),"loopback only");
                if(!Files.exists(out.resolve("audio-armed"))){
                    if(now-readyAt>45_000_000_000L)throw new IllegalStateException("Loopback recorder did not arm");
                    return;
                }
                start=now;event(mc,"baseline");return;
            }
            double elapsed=(now-start)/1e9;
            if(pending!=null){
                String status=ExpertPvPClient.instance().notifications().lastResult();
                if(!status.equals("QUEUED")){
                    if(!status.equals(pending.equals("profile-muted")?"SILENT":"STARTED"))throw new IllegalStateException("Independent output failed: "+status);
                    event(mc,pending);pending=null;
                }else if(now-pendingAt>3_000_000_000L)throw new IllegalStateException("Independent output did not start");
            }
            if(stage==0&&elapsed>1.5){signal(mc,"windowed");stage++;}
            if(stage==1&&elapsed>4){GLFW.glfwIconifyWindow(mc.getWindow().handle());event(mc,"iconify-request");stage++;}
            if(stage==2&&elapsed>5.5){signal(mc,"minimized");stage++;}
            if(stage==3&&elapsed>8){GLFW.glfwRestoreWindow(mc.getWindow().handle());mc.getWindow().toggleFullScreen();event(mc,"fullscreen-request");stage++;}
            if(stage==4&&elapsed>10){signal(mc,"fullscreen");stage++;}
            if(stage==5&&elapsed>13){mc.options.getSoundSourceOptionInstance(SoundSource.MASTER).set(0d);signal(mc,"master-muted");stage++;}
            if(stage==6&&elapsed>16){signal(mc,"profile-muted");stage++;}
            if(stage==7&&elapsed>19){
                if(mc.getWindow().isFullscreen())mc.getWindow().toggleFullScreen();
                Files.writeString(out.resolve("audio-complete"),"done");mc.stop();stage++;
            }
        }catch(Exception ex){
            try{Files.writeString(out.resolve("error.txt"),ex.toString());}catch(Exception ignored){ }
            mc.stop();
        }
    }
    private void signal(Minecraft mc,String name){
        var app=ExpertPvPClient.instance();AtomicLong time=new AtomicLong();
        var detector=new DuelDetector((DuelDetector.Alert alert)->app.notifications().play(alert),()->true,time::get);
        var profiles=dev.expertpvp.duel.DuelProfiles.defaults(new dev.expertpvp.config.ClientConfig());
        profiles.servers.getFirst().notification.tone=dev.expertpvp.config.ClientConfig.Sound.SOFT_PING;
        profiles.servers.getFirst().notification.volume=name.equals("profile-muted")?0:.7f;
        detector.configure(profiles);
        detector.connect("play.pvplegacy.net");time.set(4_000);
        detector.observe(DuelDetector.Source.SYSTEM,"You can use \"/leave\" to leave the game.");
        for(int i=0;i<5;i++)detector.observe(DuelDetector.Source.SYSTEM,"Round 1 has started.");
        pending=name;pendingAt=System.nanoTime();
    }
    private void event(Minecraft mc,String name){
        Map<String,Object> e=new LinkedHashMap<>();e.put("name",name);e.put("seconds",(System.nanoTime()-start)/1e9);
        e.put("windowActive",mc.isWindowActive());e.put("iconified",GLFW.glfwGetWindowAttrib(mc.getWindow().handle(),GLFW.GLFW_ICONIFIED)==1);
        e.put("fullscreen",mc.getWindow().isFullscreen());e.put("nativeMonitor",GLFW.glfwGetWindowMonitor(mc.getWindow().handle())!=0);
        e.put("masterVolume",mc.options.getSoundSourceVolume(SoundSource.MASTER));e.put("emitted",ExpertPvPClient.instance().notifications().emitted());
        e.put("uiVolume",mc.options.getSoundSourceVolume(SoundSource.UI));e.put("oldHudDuelVolume",ExpertPvPClient.instance().config().get().duelVolume);
        e.put("attempted",ExpertPvPClient.instance().notifications().attempted());e.put("audioEngineResult",ExpertPvPClient.instance().notifications().lastResult());
        events.add(e);
        try{Files.writeString(out.resolve("events.json"),ConfigManager.JSON.toJson(events));}catch(java.io.IOException ex){throw new RuntimeException(ex);}
    }
}
