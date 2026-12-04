package dev.expertpvp.music;
import dev.expertpvp.music.bridge.*;
import dev.expertpvp.config.*;
import dev.expertpvp.hud.HudLayout;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
final class MusicContractTest {
 @Test void envelopeFitsRealYandexCoverAndTimesRemainExact(){assertTrue(MusicBridgeSupervisor.Limits.DEFAULT.queuedBytes()>=MusicBridgeSupervisor.Limits.DEFAULT.lineBytes());String payload="A".repeat(180000);var parsed=BoundedJson.object("{\"base64\":\""+payload+"\",\"ticks\":\"134394597360075472\"}");assertEquals(payload,parsed.get("base64"));assertEquals("134394597360075472",parsed.get("ticks"));assertThrows(IllegalArgumentException.class,()->BoundedJson.object("{\"x\":1,\"x\":2}"));}
 @Test void disabledServiceDoesNotStartWorker(){var service=new MusicService();service.tick(false);assertFalse(service.view().enabled());assertNull(service.view().track());service.close();service.tick(true);assertFalse(service.view().enabled());}
 @Test void musicDefaultsSurviveOldConfigAndDockAtAnyResolution(){var c=new ClientConfig();c.widgets.remove("music");c.validate();var w=c.widgets.get("music");assertTrue(w.dockToHotbar);for(int width:new int[]{640,960,1280}){var b=HudLayout.resolve(w,width,360,174,48,.8f);assertEquals(width/2f-113-b.width(),b.x(),.01);assertTrue(b.y()+b.height()<360);}HudLayout.place(w,12,20,640,360,139,38);assertFalse(w.dockToHotbar);}
 @Test void pausedTimelineAndUnsupportedCommandsStayHonest(){var s=new MusicService.Source("s1",1,"Chrome","Paused");var t=new MusicService.Track(s,"Title","Artist","","Paused",30,120,1,0,System.nanoTime()-2_000_000_000L,Map.of("seek",false),"",null,null,"");assertEquals(30,t.current());assertFalse(t.can("seek"));assertFalse(t.can("shuffle"));assertEquals("2:05",MusicService.time(125));}
 @Test @EnabledOnOs(OS.WINDOWS)
 void bundledHelperLaunchesReadOnlyAndRetiresItsExecutable(@TempDir Path temp) throws Exception {
     Path directory=temp.resolve("native");
     Files.createDirectory(directory);
     Path oldCache=directory.resolve("music-previous.exe");
     Files.writeString(oldCache,"leftover cache");
     var helper=WindowsMusicHelper.bundled(directory);
     var launch=helper.start(List.of(oldCache.toString()));
     var process=launch.process();
     try(var guard=launch.executableGuard()){
         try {
             process.getOutputStream().close();
             assertTrue(process.waitFor(10,TimeUnit.SECONDS),"Read-only helper did not exit after EOF");
             assertEquals(0,process.exitValue());
         } finally {
             if(process.isAlive()){
                 process.destroyForcibly();
                 process.waitFor(10,TimeUnit.SECONDS);
             }
         }
     }
     try(var entries=Files.list(directory)){
         assertEquals(List.of(oldCache),entries.toList());
     }
 }
}
