package dev.expertpvp.test;
import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.music.*;
import dev.expertpvp.screens.*;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import java.nio.file.*;
import java.util.*;

/** Programmatic real-client screenshots; synthetic track clearly marked, no private cover/title saved. */
public final class MusicAcceptanceTest implements FabricClientGameTest {
 private static void check(boolean value,String detail){if(!value)throw new AssertionError(detail);}
 @Override public void runTest(ClientGameTestContext ctx){
  Path out=Path.of(System.getProperty("expertpvp.evidence","verification/music/client"));Map<String,Object> results=new LinkedHashMap<>();
  try{
   var app=ExpertPvPClient.instance();
   long bindings=ctx.computeOnClient(mc->Arrays.stream(mc.options.keyMappings).filter(k->Set.of("key.expertpvp.music.pause","key.expertpvp.music.next","key.expertpvp.music.previous").contains(k.getName())).count());
   check(bindings==3,"Three music transport key mappings registered");results.put("musicTransportBindings",bindings);
   ctx.runOnClient(mc->{mc.getWindow().setWindowed(1280,720);mc.options.guiScale().set(2);mc.resizeDisplay();app.config().get().musicEnabled=true;});
   ctx.waitTicks(180);
   var live=app.music().view();results.put("realWindowsSessions",live.sources().stream().map(s->Map.of("source",s.label(),"generation",s.generation())).toList());results.put("actualMetadataPresent",live.track()!=null&&!live.track().title().isEmpty());results.put("actualCoverDecoded",live.track()!=null&&live.track().cover()!=null);
   var yandex=live.sources().stream().filter(s->s.app().equals("ru.yandex.desktop.music")).findFirst();
   if(yandex.isPresent()){
    ctx.runOnClient(mc->app.music().select(yandex.get().key()));ctx.waitTicks(60);var original=app.music().view().track();check(original!=null&&original.source().app().equals("ru.yandex.desktop.music"),"Selected Yandex metadata");
    ctx.runOnClient(mc->app.music().command("pause"));ctx.waitTicks(60);var paused=app.music().view().track();check(paused!=null&&paused.state().equals("Paused"),"Yandex pause readback");results.put("yandexPauseViaMod","PASS");
    if(paused.can("seek")&&paused.duration()>20){ctx.runOnClient(mc->app.music().command("seek",Map.of("position100ns","125000000")));ctx.waitTicks(60);var sought=app.music().view().track();check(sought!=null&&Math.abs(sought.current()-12.5)<.1,"Yandex seek125000000 readback");results.put("yandexSeekViaMod","PASS; 12.5 seconds OS readback");ctx.runOnClient(mc->app.music().command("seek",Map.of("position100ns",Long.toString(Math.round(original.current()*1e7)))));ctx.waitTicks(40);}
    if(original.state().equals("Playing")){ctx.runOnClient(mc->app.music().command("play"));ctx.waitTicks(60);check(app.music().view().track()!=null&&app.music().view().track().state().equals("Playing"),"Yandex play readback");results.put("yandexPlayViaMod","PASS");}
   }else results.put("yandexControlsViaMod","BLOCKED: no active desktop session");
   ctx.runOnClient(mc->{app.config().get().musicEnabled=false;app.music().tick(false);});ctx.waitTicks(50);
   results.put("offControllerThreads",Thread.getAllStackTraces().keySet().stream().filter(t->t.isAlive()&&(t.getName().startsWith("expertmusic-controller")||t.getName().startsWith("expertmusic-bridge"))).count());
   check(((Number)results.get("offControllerThreads")).longValue()==0,"Music owned threads stopped");
   var source=new MusicService.Source("fixture",1,"ExpertMusic · UI fixture","Playing");
   var image=new java.awt.image.BufferedImage(96,96,java.awt.image.BufferedImage.TYPE_INT_ARGB);for(int y=0;y<96;y++)for(int x=0;x<96;x++)image.setRGB(x,y,0xFF000000|((30+x)*65536+(60+y)*256+180));var bytes=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(image,"PNG",bytes);
   var track=new MusicService.Track(source,"Midnight Drive","ExpertMusic · UI fixture","Synthetic visual fixture","Playing",42,198,1,0,System.nanoTime(),Map.of("play",true,"pause",true,"next",true,"previous",true,"seek",true),"",null,bytes.toByteArray(),"fixture-cover");
   var field=MusicService.class.getDeclaredField("view");field.setAccessible(true);
   ctx.runOnClient(mc->{try{field.set(app.music(),new MusicService.View(List.of(source),track,"UI fixture · synthetic track",true));}catch(Exception e){throw new RuntimeException(e);}mc.setScreen(new MusicScreen(null,app));});ctx.waitTicks(10);
   Files.createDirectories(out);Files.copy(ctx.takeScreenshot("music-menu-fixture"),out.resolve("music-menu-fixture.png"),StandardCopyOption.REPLACE_EXISTING);
   Files.createDirectories(out.resolve("motion"));for(int frame=0;frame<12;frame++){ctx.waitTicks(2);Files.copy(ctx.takeScreenshot("music-motion-"+frame),out.resolve("motion/"+frame+".png"),StandardCopyOption.REPLACE_EXISTING);}
   ctx.runOnClient(mc->{mc.setScreen(new HudEditorScreen(null,app,app.config().get(),c->{}));});ctx.waitTicks(10);Files.copy(ctx.takeScreenshot("music-hud-editor-fixture"),out.resolve("music-hud-editor-fixture.png"),StandardCopyOption.REPLACE_EXISTING);
   ctx.getInput().pressKey(org.lwjgl.glfw.GLFW.GLFW_KEY_TAB);ctx.waitTicks(2);ctx.getInput().releaseKey(org.lwjgl.glfw.GLFW.GLFW_KEY_TAB);ctx.waitTicks(4);Files.copy(ctx.takeScreenshot("music-hud-clean-fixture"),out.resolve("music-hud-clean-fixture.png"),StandardCopyOption.REPLACE_EXISTING);
   ctx.runOnClient(mc->{mc.getWindow().setWindowed(960,540);mc.resizeDisplay();mc.setScreen(new MusicScreen(null,app));});ctx.waitTicks(10);Files.copy(ctx.takeScreenshot("music-menu-small-fixture"),out.resolve("music-menu-small-fixture.png"),StandardCopyOption.REPLACE_EXISTING);
   ctx.runOnClient(mc->{mc.options.guiScale().set(3);mc.resizeDisplay();mc.setScreen(new MusicScreen(null,app));});ctx.waitTicks(10);Files.copy(ctx.takeScreenshot("music-menu-compact-fixture"),out.resolve("music-menu-compact-fixture.png"),StandardCopyOption.REPLACE_EXISTING);
   ctx.runOnClient(mc->{app.music().close();MusicArt.clear();mc.setScreen(new net.minecraft.client.gui.screens.TitleScreen());});ctx.waitTicks(2);
   results.put("status","PASS");results.put("visualEvidence","Actual Minecraft UI with explicitly synthetic metadata and cover; NOT real service playback proof");results.put("controlsSpotifyBrowserRuntime","NOT_RUN; research Windows route applies, service-specific runtime not claimed");
  }catch(Throwable e){results.put("status","FAIL");results.put("error",e.toString());throw new RuntimeException(e);}finally{try{Files.createDirectories(out);Files.writeString(out.resolve("results.json"),dev.expertpvp.config.ConfigManager.JSON.toJson(results));}catch(Exception ignored){}}
 }
}
