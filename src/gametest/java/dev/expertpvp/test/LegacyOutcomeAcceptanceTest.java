package dev.expertpvp.test;

import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.duel.DuelEvent;
import dev.expertpvp.screens.CombatReviewScreen;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Real client/local server pipeline. All result/lobby sentences are injected test observations. */
public final class LegacyOutcomeAcceptanceTest implements FabricClientGameTest {
 private final Map<String,Object> results=new LinkedHashMap<>();
 private static void check(boolean condition,String text){if(!condition)throw new AssertionError(text);}
 private void say(ClientGameTestContext ctx,String message){ctx.runOnClient(mc->ExpertPvPClient.instance().observeDuel(DuelEvent.Source.SYSTEM,message,DuelEvent.Change.APPEARED));}
 @Override public void runTest(ClientGameTestContext ctx){
  Path out=Path.of(System.getProperty("expertpvp.evidence"));
  var app=ExpertPvPClient.instance();
  if(Boolean.getBoolean("expertpvp.replayLookProbe")){ReplayLookProbe.run(ctx,app,out);return;}
  if(Boolean.getBoolean("expertpvp.arenaProbe")){arenaProbe(ctx,app,out);return;}
  try{
   ctx.runOnClient(mc->{app.config().get().musicEnabled=false;app.music().tick(false);mc.getWindow().setWindowed(1280,720);mc.options.guiScale().set(2);mc.resizeDisplay();});
   language(ctx,"en_us","Apply");
   try(var world=ctx.worldBuilder().create()){
    world.getClientWorld().waitForChunksRender();ctx.waitTicks(10);
    var settings=ctx.computeOnClient(mc->{var s=app.moduleSettings().get();s.analyticsEnabled=true;s.recordingEnabled=true;s.autoOpenReview=true;return app.applyModuleSettingsAsync(s);});settings.get(10,TimeUnit.SECONDS);
    exerciseAwareness(ctx,world,out,app);
    for(String scenario:List.of("WIN","LOSS","DRAW","TEAM_WIN","TEAM_LOSS")){
     boolean teamCase=scenario.startsWith("TEAM_");String outcome=teamCase?scenario.substring(5):scenario;
     if(teamCase){world.getServer().runOnServer(server->{var scoreboard=server.getScoreboard();var team=scoreboard.getPlayerTeam("expertpvp-qa");if(team==null)team=scoreboard.addPlayerTeam("expertpvp-qa");team.setDisplayName(net.minecraft.network.chat.Component.literal(outcome.equals("WIN")?"Red Team":"Blue Team"));var player=server.getPlayerList().getPlayers().getFirst();scoreboard.addPlayerToTeam(player.getScoreboardName(),team);});ctx.waitTicks(10);}
     String own=ctx.computeOnClient(mc->mc.player.getName().getString());
     ctx.runOnClient(mc->{mc.setScreen(null);app.duels().lifecycle().connect("play.pvplegacy.net",mc.player.getUUID(),own);});
     say(ctx,"Round 1 has started.");ctx.waitTicks(3);
     if(scenario.equals("WIN"))ctx.runOnClient(mc->{
      var ownId=mc.player.getUUID();var target=UUID.fromString("11111111-1111-1111-1111-111111111112");
      java.util.function.Consumer<dev.expertpvp.analytics.AnalyticsModel.Observation> inject=observation->app.matchModules().observe(new dev.expertpvp.analytics.AnalyticsModel.RawObservation(observation,dev.expertpvp.analytics.AnalyticsModel.Quality.CONFIRMED,dev.expertpvp.analytics.AnalyticsModel.Provenance.SERVER_OBSERVED,"synthetic.stats.fixture"));
      inject.accept(new dev.expertpvp.analytics.AnalyticsModel.SelfHealth(20,20,0));inject.accept(new dev.expertpvp.analytics.AnalyticsModel.SelfHealth(16,20,0));
      for(int i=0;i<4;i++){inject.accept(new dev.expertpvp.analytics.AnalyticsModel.AttackAttempt(target,1d,3d,dev.expertpvp.analytics.AnalyticsModel.DistanceFormula.CENTER_3D,false));if(i<2)inject.accept(new dev.expertpvp.analytics.AnalyticsModel.DamageObserved(ownId,target,null));}
     });
     if(scenario.equals("WIN")){
      latencySample(ctx,25,55);
      ctx.waitTicks(6);latencySample(ctx,31,170);
      ctx.waitTicks(6);latencySample(ctx,28,184);
      ctx.waitTicks(65);latencySample(ctx,28,40);
      say(ctx,own+" has won the round.");
      ctx.waitTicks(7);say(ctx,"Round 2 has started.");ctx.waitTicks(5);
      latencySample(ctx,91,207);
      ctx.waitTicks(6);latencySample(ctx,95,219);
     }
     say(ctx,outcome.equals("DRAW")?"The game was a draw!":"\n"+(teamCase?"§cRed Team":outcome.equals("WIN")?own:"OutcomeRival")+" has won the game!\n");
     ctx.waitTicks(100);
     check(ctx.computeOnClient(mc->mc.screen==null&&app.duels().lifecycle().snapshot().active()),"No review before lobby for "+outcome);
     check(ctx.computeOnClient(mc->app.duels().lifecycle().snapshot().outcome().name().equals(outcome)),"Resolved "+outcome);
     say(ctx,"Welcome back to the lobby.");ctx.waitTicks(40);
     check(ctx.computeOnClient(mc->mc.screen==null&&app.duels().lifecycle().snapshot().active()),"Lobby settling delay "+outcome);
     ctx.waitTicks(50);for(int attempt=0;attempt<20&&!ctx.computeOnClient(mc->mc.screen instanceof CombatReviewScreen);attempt++)ctx.waitTicks(5);
     results.put("recording-"+scenario,ctx.computeOnClient(mc->app.matchModules().recording().lastClosed().map(segment->segment.captureResult().status()+": "+segment.captureResult().reason()).orElse("NO_CLOSED_SEGMENT")));
     check(ctx.computeOnClient(mc->app.matchModules().recording().lastClosed().map(segment->segment.captureResult().status()==dev.expertpvp.replay.capture.CaptureStatus.READY).orElse(false)),"Recording committed READY for "+scenario);
     check(ctx.computeOnClient(mc->mc.screen instanceof CombatReviewScreen),"Review opens after lobby for "+outcome);
     check(ctx.computeOnClient(mc->app.matchModules().lastSummary().map(s->s.outcome().name().equals(outcome)&&s.reason().equals("OBSERVED")).orElse(false)),"Actual collected summary "+outcome);
     Files.createDirectories(out);Files.copy(ctx.takeScreenshot("legacy-outcome-"+scenario),out.resolve("review-"+scenario+".png"),StandardCopyOption.REPLACE_EXISTING);
     results.put(scenario,"PASS: real client parser -> lifecycle -> summary -> review, no menu before injected lobby");
     if(scenario.equals("WIN")){
      check(ctx.computeOnClient(mc->app.matchModules().lastSummary().orElseThrow().metrics().get("estimated_accuracy_percent").value()==50d),"Estimated accuracy fixture rendered from preserved summary");
      showLatencyGraph(ctx,out);
      results.put("practicalStats","PASS: 4 fixture attacks, 2 associated damage observations -> estimate50%, strict accuracy remains unknown");
      ctx.runOnClient(mc->mc.screen.mouseScrolled(100,180,0,-2));ctx.waitTicks(3);
      Files.copy(ctx.takeScreenshot("practical-estimates"),out.resolve("practical-estimates.png"),StandardCopyOption.REPLACE_EXISTING);
      Object level=ctx.computeOnClient(mc->mc.level);Object connection=ctx.computeOnClient(mc->mc.getConnection());
      check(ctx.computeOnClient(mc->app.replayUi().openReplay(mc.screen,app.matchModules().lastSummary().orElseThrow().matchId(),null)),"Open actual captured replay");
      for(int attempt=0;attempt<60&&!ctx.computeOnClient(mc->mc.screen instanceof dev.expertpvp.screens.ReplayPlayerScreen p&&p.controller().diagnostics().state()==dev.expertpvp.replay.player.ReplayPlayerController.State.READY);attempt++)ctx.waitTicks(5);
      check(ctx.computeOnClient(mc->mc.screen instanceof dev.expertpvp.screens.ReplayPlayerScreen p&&p.controller().diagnostics().state()==dev.expertpvp.replay.player.ReplayPlayerController.State.READY),"3D player READY for actual recorded journal");
      ctx.runOnClient(mc->{var p=(dev.expertpvp.screens.ReplayPlayerScreen)mc.screen;p.controller().seekUs(p.controller().clock().startUs()+1_000_000);});
      for(int attempt=0;attempt<60&&!ctx.computeOnClient(mc->mc.screen instanceof dev.expertpvp.screens.ReplayPlayerScreen p&&p.geometry()!=null&&p.geometry().diagnostics().nativeBlockQuads()>0&&p.viewport().diagnosticSnapshot().texturedDrawCalls()>0);attempt++)ctx.waitTicks(5);
      check(ctx.computeOnClient(mc->mc.screen instanceof dev.expertpvp.screens.ReplayPlayerScreen p&&p.geometry()!=null&&p.geometry().diagnostics().nativeBlockQuads()>0&&p.viewport().diagnosticSnapshot().texturedDrawCalls()>0),"Recorded world produces native block quads and textured draw calls");
      results.put("playerRender",ctx.computeOnClient(mc->{var p=(dev.expertpvp.screens.ReplayPlayerScreen)mc.screen;return "PASS: nativeBlockQuads="+p.geometry().diagnostics().nativeBlockQuads()+", texturedDrawCalls="+p.viewport().diagnosticSnapshot().texturedDrawCalls();}));
      check(ctx.computeOnClient(mc->mc.level==level&&mc.getConnection()==connection&&mc.getConnection().getConnection().isConnected()),"Replay keeps live level and transport");
      Files.copy(ctx.takeScreenshot("actual-recorded-replay"),out.resolve("actual-recorded-replay.png"),StandardCopyOption.REPLACE_EXISTING);results.put("player3D","PASS: actual captured recording opened READY; live level/connection retained");ctx.runOnClient(mc->mc.screen.onClose());ctx.waitTicks(10);
     }
     ctx.runOnClient(mc->mc.screen.onClose());ctx.waitTicks(2);
    }
    ctx.runOnClient(mc->{mc.setScreen(null);app.duels().lifecycle().connect("play.pvplegacy.net",mc.player.getUUID(),mc.player.getName().getString());});
    say(ctx,"Round 1 has started.");String own=ctx.computeOnClient(mc->mc.player.getName().getString());say(ctx,own+" has won the game!");ctx.waitTicks(100);
    say(ctx,"You can use \"/leave\" to leave the game.");ctx.waitTicks(60);
    check(ctx.computeOnClient(mc->mc.screen==null&&app.duels().lifecycle().snapshot().active()),"Missing lobby then next duel cannot auto-open review");
    results.put("missingLobbyNextDuel","PASS: no premature or supersession menu");ctx.runOnClient(mc->app.duels().lifecycle().reset());
    ctx.waitTicks(60);
    ctx.runOnClient(mc->{try{
     var summary=app.matchModules().lastSummary().orElseThrow();var data=new dev.expertpvp.review.ReviewData(summary.matchId(),summary.start(),summary.end(),summary,null,List.of(),true,null);
     var field=dev.expertpvp.core.ReplayUiCoordinator.class.getDeclaredField("stored");field.setAccessible(true);var stored=field.get(app.replayUi());
     var method=stored.getClass().getDeclaredMethod("openReview",net.minecraft.client.gui.screens.Screen.class,UUID.class,dev.expertpvp.review.ReviewData.class);method.setAccessible(true);method.invoke(stored,null,UUID.randomUUID(),data);
    }catch(Exception e){throw new RuntimeException(e);}});ctx.waitTicks(60);
    check(ctx.computeOnClient(mc->mc.screen instanceof CombatReviewScreen),"Unavailable recording falls back to preserved statistics");results.put("statisticsFallback","PASS: missing catalog view cannot hide statistics");ctx.runOnClient(mc->mc.screen.onClose());
    localeChecks(ctx,app,out);
   }
   ctx.runOnClient(mc->mc.setScreen(new net.minecraft.client.gui.screens.TitleScreen()));ctx.waitTicks(2);
   results.put("status","PASS");results.put("livePvPLegacyServer","NOT_RUN; actual server text formats replayed in isolated local client");
  }catch(Throwable failure){results.put("status","FAIL");results.put("error",failure.toString());throw new RuntimeException(failure);}
  finally{try{Files.createDirectories(out);Files.writeString(out.resolve("results.json"),dev.expertpvp.config.ConfigManager.JSON.toJson(results));}catch(Exception e){throw new RuntimeException(e);}}
 }
 private void latencySample(ClientGameTestContext ctx,int self,int peer) {
  ctx.runOnClient(mc->{
   var app=ExpertPvPClient.instance();
   var quality=dev.expertpvp.analytics.AnalyticsModel.Quality.OBSERVED;
   var provenance=dev.expertpvp.analytics.AnalyticsModel.Provenance.SERVER_OBSERVED;
   app.matchModules().observe(new dev.expertpvp.analytics.AnalyticsModel.RawObservation(new dev.expertpvp.analytics.AnalyticsModel.PingSample(self),quality,provenance,"synthetic.latency"));
   app.matchModules().observe(new dev.expertpvp.analytics.AnalyticsModel.RawObservation(new dev.expertpvp.analytics.AnalyticsModel.ParticipantPing(UUID.fromString("11111111-1111-1111-1111-111111111112"),"Latency fixture",peer),quality,provenance,"synthetic.latency"));
  });
 }
 private void showLatencyGraph(ClientGameTestContext ctx,Path out)throws Exception{
  ctx.runOnClient(mc->{
   var review=(CombatReviewScreen)mc.screen;
   var source=review.data().summary().latency();
   check(source.size()==2&&source.stream().allMatch(series->series.points().size()==6),"Stored projection retains both latency series");
   check(review.data().summary().rounds().size()==2,"Stored projection retains both rounds");
   var r=review.controls().get("latency");
   review.mouseClicked(new net.minecraft.client.input.MouseButtonEvent(r.centerX(),r.centerY(),new net.minecraft.client.input.MouseButtonInfo(0,0)),false);
  });
  ctx.waitTicks(3);
  check(ctx.computeOnClient(mc->!(mc.screen instanceof CombatReviewScreen)&&mc.screen.getTitle().getString().equals("Observed latency")),"English comparative latency graph opened");
  moveCursor(ctx,100,128);
  ctx.waitTicks(2);
  check(ctx.computeOnClient(mc->{
   String tooltip=latencyTooltip(mc.screen,100);
   return tooltip.contains("You · 28 ms")||tooltip.contains("You · 25 ms")||tooltip.contains("You · 31 ms");
  }),"Entire match tooltip includes own round-one sample");
  Files.copy(ctx.takeScreenshot("awareness-latency"),out.resolve("awareness-latency.png"),StandardCopyOption.REPLACE_EXISTING);
  ctx.clickScreenButton("Entire match");ctx.waitTicks(5);
  Files.copy(ctx.takeScreenshot("latency-round-picker"),out.resolve("latency-round-picker.png"),StandardCopyOption.REPLACE_EXISTING);
  int x=ctx.computeOnClient(mc->mc.screen.width-18);
  moveCursor(ctx,x,105);ctx.getInput().pressMouse(org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT);ctx.waitTicks(5);
  check(ctx.computeOnClient(mc->mc.screen.children().stream().anyMatch(child->child instanceof net.minecraft.client.gui.components.AbstractWidget w&&w.getMessage().getString().equals("Round 2"))),"Round picker selects round two");
  moveCursor(ctx,120,128);ctx.waitTicks(2);
  check(ctx.computeOnClient(mc->{
   String tooltip=latencyTooltip(mc.screen,120);
   return (tooltip.contains("You · 91 ms")||tooltip.contains("You · 95 ms"))
       &&(tooltip.contains("Latency fixture · 207 ms")||tooltip.contains("Latency fixture · 219 ms"));
  }),"Round-two tooltip contains both players' actual round-two samples");
  Files.copy(ctx.takeScreenshot("latency-round-two"),out.resolve("latency-round-two.png"),StandardCopyOption.REPLACE_EXISTING);
  ctx.clickScreenButton("Round 2");ctx.waitTicks(3);
  moveCursor(ctx,x,65);ctx.getInput().pressMouse(org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT);ctx.waitTicks(3);
  check(ctx.computeOnClient(mc->mc.screen.children().stream().anyMatch(child->child instanceof net.minecraft.client.gui.components.AbstractWidget w&&w.getMessage().getString().equals("Entire match"))),"Round picker returns to entire match");
  ctx.runOnClient(mc->mc.screen.onClose());
  results.put("latencyGraph","PASS: entire match, round picker, shared tooltip for both actual samples in round two, and return to entire match; injected RTT fixtures");
 }

 private String latencyTooltip(net.minecraft.client.gui.screens.Screen screen,int x)throws Exception{
  var method=screen.getClass().getDeclaredMethod("hoverText",int.class);
  method.setAccessible(true);
  @SuppressWarnings("unchecked")
  var lines=(List<net.minecraft.network.chat.Component>)method.invoke(screen,x);
  return String.join("\n",lines.stream().map(net.minecraft.network.chat.Component::getString).toList());
 }

 private void moveCursor(ClientGameTestContext ctx,int x,int y){
  double[] raw=ctx.computeOnClient(mc->new double[]{x*mc.getWindow().getScreenWidth()/(double)mc.screen.width,y*mc.getWindow().getScreenHeight()/(double)mc.screen.height});
  ctx.getInput().setCursorPos(raw[0],raw[1]);
 }

 private void checkFoodTooltips(ClientGameTestContext ctx,Path out)throws Exception{
  int checked=ctx.computeOnClient(mc->{
   var context=net.minecraft.world.item.Item.TooltipContext.of(mc.level);
   var flag=net.minecraft.world.item.TooltipFlag.NORMAL;
   var all=net.minecraft.core.registries.BuiltInRegistries.ITEM.stream().map(net.minecraft.world.item.Item::getDefaultInstance)
       .filter(stack->stack.has(net.minecraft.core.component.DataComponents.FOOD)&&stack.has(net.minecraft.core.component.DataComponents.CONSUMABLE)).toList();
   for(var food:all){
    var lines=food.getTooltipLines(context,mc.player,flag).stream().map(net.minecraft.network.chat.Component::getString).toList();
    check(lines.stream().anyMatch(text->text.startsWith("Hunger +"))&&lines.stream().anyMatch(text->text.startsWith("Healing from the item")),food+" has both tooltip lines");
   }
   var apple=mc.player.getMainHandItem().getTooltipLines(context,mc.player,flag).stream().map(net.minecraft.network.chat.Component::getString).toList();
   check(apple.contains("Hunger +4  ·  Saturation +9.6")&&apple.contains("Healing from the item ≈ +4 HP"),"Golden apple shows nutrient values and regeneration estimate");
   check(apple.stream().noneMatch(text->text.startsWith("Right now:")),"Food tooltip omits the redundant live forecast row");
   return all.size();
  });
  int[] slot=ctx.computeOnClient(mc->{
   var bounds=(dev.expertpvp.mixin.ContainerBoundsAccessor)mc.screen;
   return new int[]{bounds.expertpvp$left()+16+mc.player.getInventory().getSelectedSlot()*18,bounds.expertpvp$top()+150};
  });
  moveCursor(ctx,slot[0],slot[1]);ctx.waitTicks(3);
  Files.copy(ctx.takeScreenshot("food-tooltip"),out.resolve("food-tooltip.png"),StandardCopyOption.REPLACE_EXISTING);
  moveCursor(ctx,slot[0]+18,slot[1]);ctx.waitTicks(3);
  check(ctx.computeOnClient(mc->dev.expertpvp.awareness.NutritionHud.healthGain(mc.player,ExpertPvPClient.instance().config().get())==0),"Hovered bread replaces the held golden apple preview");
  Files.copy(ctx.takeScreenshot("food-preview-bread"),out.resolve("food-preview-bread.png"),StandardCopyOption.REPLACE_EXISTING);
  results.put("foodTooltips","PASS: "+checked+" default consumable food stacks have hunger, saturation and healing; golden apple reports +4 hunger, +9.6 saturation and approximately +4 HP");
 }
 private void checkFoodStyle(ClientGameTestContext ctx,Path out,ExpertPvPClient app)throws Exception{
  var original=ctx.computeOnClient(mc->dev.expertpvp.config.ConfigManager.copy(app.config().get()));
  ctx.runOnClient(mc->mc.setScreen(new dev.expertpvp.screens.SettingsScreen(null,app)));
  ctx.waitTicks(4);
  check(!ctx.tryClickScreenButton("Nutrition"),"Nutrition is nested in the collapsed Combat group");
  ctx.clickScreenButton("Combat");
  ctx.clickScreenButton("Nutrition");
  ctx.clickScreenButton("Interface");
  check(ctx.computeOnClient(mc->mc.screen.children().stream().anyMatch(child->child instanceof net.minecraft.client.gui.components.AbstractWidget w
      &&w.visible&&w.getMessage().getString().equals("HUD"))),"Interface group exposes HUD");
  ctx.clickScreenButton("Combat");
  ctx.waitTicks(5);
  pickFoodColor(ctx,"Hunger preview color  ·  ","#38FF9AC0");
  ctx.runOnClient(mc->{
   var style=((dev.expertpvp.screens.SettingsScreen)mc.screen).draft().awareness.foodStyle;
   check(style.customHunger&&style.hungerColor==0x38ff9a&&Math.abs(style.hungerOpacity-192/255f)<.001f,"Color Studio applied RGB and alpha to the food draft");
  });
  String label="Hunger preview opacity (%)";
  var slider=revealSetting(ctx,label);
  moveCursor(ctx,slider[0],slider[1]);ctx.getInput().pressMouse(org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT);
  ctx.waitTicks(2);
  check(ctx.computeOnClient(mc->Math.abs(((dev.expertpvp.screens.SettingsScreen)mc.screen).draft().awareness.foodStyle.hungerOpacity-.50f)<.03f),
      "Opacity slider changes just the hunger layer");
  pickFoodColor(ctx,"Current saturation color  ·  ","#FFD44CFF");
  pickFoodColor(ctx,"Saturation preview color  ·  ","#AF63FFCC");
  pickFoodColor(ctx,"Health preview color  ·  ","#47CAFFB8");
  ctx.waitTicks(5);
  Files.copy(ctx.takeScreenshot("food-style-settings"),out.resolve("food-style-settings.png"),StandardCopyOption.REPLACE_EXISTING);
  ctx.clickScreenButton("Apply");ctx.waitTicks(6);
  check(ctx.computeOnClient(mc->{
   var style=dev.expertpvp.config.ConfigManager.copy(app.config().get()).awareness.foodStyle;
   return style.hungerColor==0x38ff9a&&style.customHunger&&style.saturationColor==0xffd44c
       &&style.saturationPreviewColor==0xaf63ff&&style.healthColor==0x47caff&&style.customHealth
       &&Math.abs(style.hungerOpacity-.50f)<.03f;
  }),"Applied style survives copying through the persisted config codec");
  Files.copy(ctx.takeScreenshot("food-style-hud"),out.resolve("food-style-hud.png"),StandardCopyOption.REPLACE_EXISTING);
  ctx.runOnClient(mc->mc.setScreen(new dev.expertpvp.screens.SettingsScreen(null,app)));
  ctx.waitTicks(3);ctx.clickScreenButton("Combat");ctx.clickScreenButton("Nutrition");
  revealSetting(ctx,"Reset food preview style");
  ctx.clickScreenButton("Reset food preview style");
  check(ctx.computeOnClient(mc->{
   var style=((dev.expertpvp.screens.SettingsScreen)mc.screen).draft().awareness.foodStyle;
   return !style.customHunger&&!style.customHealth&&style.hungerOpacity==.60f&&style.saturationColor==0x7be5ff;
  }),"Scoped reset restores food defaults");
  ctx.runOnClient(mc->{app.config().apply(original);mc.setScreen(null);});
  ctx.waitTicks(3);
  results.put("foodStyle","PASS: native Nutrition screen opens Color Studio, applies RGBA, shows custom HUD colors and resets the food style");
  results.put("settingsGroups","PASS: Combat and Interface expand into separate pages; Combat remembers its Nutrition page");
 }

 private int[] revealSetting(ClientGameTestContext ctx,String label){
  return ctx.computeOnClient(mc->{
   var row=mc.screen.children().stream().filter(child->child instanceof net.minecraft.client.gui.components.AbstractWidget w
       &&w.getMessage().getString().startsWith(label)).map(child->(net.minecraft.client.gui.components.AbstractWidget)child).findFirst().orElseThrow();
   if(!row.visible)mc.screen.mouseScrolled(250,140,0,(126-row.getY())/40d);
   check(row.visible,"Setting is visible after scrolling: "+label);
   return new int[]{row.getX()+row.getWidth()/2,row.getY()+row.getHeight()/2};
  });
 }

 private void pickFoodColor(ClientGameTestContext ctx,String label,String rgba){
  int[] control=revealSetting(ctx,label);
  moveCursor(ctx,control[0],control[1]);ctx.getInput().pressMouse(org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT);
  ctx.waitFor(mc->mc.screen instanceof dev.expertpvp.screens.ColorStudioScreen,40);
  ctx.runOnClient(mc->{
   var hex=mc.screen.children().stream().filter(child->child instanceof net.minecraft.client.gui.components.EditBox box
       &&box.getMessage().getString().equals("HEX · RGB / RGBA")).findFirst().orElseThrow();
   ((net.minecraft.client.gui.components.EditBox)hex).setValue(rgba);
  });
  ctx.clickScreenButton("Apply");
  ctx.waitFor(mc->mc.screen instanceof dev.expertpvp.screens.SettingsScreen,40);
 }
 private void exerciseAwareness(ClientGameTestContext ctx,net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext world,Path out,ExpertPvPClient app)throws Exception{
  Files.createDirectories(out);
  int normalFps=ctx.computeOnClient(mc->mc.getFps());
  long originalSound=dev.expertpvp.duel.IndependentNotificationAudio.latestOutputDiagnostic().token();
  ctx.runOnClient(mc->{for(var kind:dev.expertpvp.awareness.AwarenessSettings.Warning.values()){
   var alert=app.config().get().awareness.alert(kind);alert.sound=true;alert.volume=.22f;
  }});
  world.getServer().runOnServer(server->{
   var p=server.getPlayerList().getPlayers().getFirst();
   p.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
   p.setHealth(5);
   p.getFoodData().setFoodLevel(6);p.getFoodData().setSaturation(2);
   p.connection.send(new net.minecraft.network.protocol.game.ClientboundSetHealthPacket(5,6,2));
   var armor=new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_HELMET);
   armor.setDamageValue(armor.getMaxDamage()-5);
   p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD,armor);
   p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST,new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_CHESTPLATE));
   var leggings=new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_LEGGINGS);
   leggings.setDamageValue(Math.round(leggings.getMaxDamage()*.58f));
   p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.LEGS,leggings);
   p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND,new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.GOLDEN_APPLE));
   p.getInventory().setItem(1,new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BREAD));
   p.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.SPEED,200,0));
   var board=server.getScoreboard();
   var objective=board.addObjective("qa_latency",net.minecraft.world.scores.criteria.ObjectiveCriteria.DUMMY,
       net.minecraft.network.chat.Component.literal("Test score"),net.minecraft.world.scores.criteria.ObjectiveCriteria.RenderType.INTEGER,false,null);
   board.setDisplayObjective(net.minecraft.world.scores.DisplaySlot.LIST,objective);
   p.connection.send(new net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket(net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LATENCY,p));
  });
  ctx.waitTicks(50);
  check(ctx.computeOnClient(mc->app.state().health<=6&&app.state().hunger<=6&&app.state().lowestDurability<.15f),"Three live warning conditions");
  int activeFps=ctx.computeOnClient(mc->mc.getFps());
  for(int i=0;i<80&&dev.expertpvp.duel.IndependentNotificationAudio.latestOutputDiagnostic().token()<originalSound+3;i++)ctx.waitTicks(1);
  long sent=dev.expertpvp.duel.IndependentNotificationAudio.latestOutputDiagnostic().token();
  check(sent==originalSound+3,"Each of three low conditions requested one sound");
  ctx.waitTicks(25);
  var audio=dev.expertpvp.duel.IndependentNotificationAudio.latestOutputDiagnostic();
  check(audio.token()==sent,"Warning audio does not loop while conditions remain active");
  results.put("warningAudioRequests","PASS: three original requests, no repeats");
  results.put("warningAudioOutput",audio.stage()+"; PCM bytes written by last signal: "+audio.writtenBytes());
  results.put("fpsSpotCheck",Map.of("beforeWarnings",normalFps,"threeWarningsWithFoodAndEffect",activeFps,"method","Minecraft FPS counters; isolated sample, not soak"));
  Files.copy(ctx.takeScreenshot("awareness-active"),out.resolve("awareness-active.png"),StandardCopyOption.REPLACE_EXISTING);
  check(ctx.computeOnClient(mc->dev.expertpvp.awareness.NutritionHud.healthGain(mc.player,app.config().get())==4),"Held golden apple forecasts four HP");
  ctx.runOnClient(mc->app.config().get().awareness.foodPreview=false);
  ctx.waitTicks(2);
  Files.copy(ctx.takeScreenshot("food-preview-off"),out.resolve("food-preview-off.png"),StandardCopyOption.REPLACE_EXISTING);
  ctx.runOnClient(mc->{app.config().get().awareness.foodPreview=true;app.config().get().hideVanillaHealth=false;});
  ctx.waitTicks(2);
  Files.copy(ctx.takeScreenshot("food-preview-vanilla-hearts"),out.resolve("food-preview-vanilla-hearts.png"),StandardCopyOption.REPLACE_EXISTING);
  ctx.runOnClient(mc->app.config().get().hideVanillaHealth=true);
  checkFoodStyle(ctx,out,app);
  ctx.getInput().holdKey(org.lwjgl.glfw.GLFW.GLFW_KEY_TAB);
  ctx.waitTicks(5);
  Files.copy(ctx.takeScreenshot("awareness-tab"),out.resolve("awareness-tab.png"),StandardCopyOption.REPLACE_EXISTING);
  ctx.getInput().releaseKey(org.lwjgl.glfw.GLFW.GLFW_KEY_TAB);
  ctx.runOnClient(mc->mc.setScreen(new net.minecraft.client.gui.screens.ChatScreen("",false)));
  ctx.waitTicks(2);
  Files.copy(ctx.takeScreenshot("awareness-chat-transition"),out.resolve("awareness-chat-transition.png"),StandardCopyOption.REPLACE_EXISTING);
  ctx.waitTicks(10);
  check(ctx.computeOnClient(mc->app.combatHud().owns(mc)),"Combat HUD owner stays active over chat");
  Files.copy(ctx.takeScreenshot("awareness-chat"),out.resolve("awareness-chat.png"),StandardCopyOption.REPLACE_EXISTING);
  ctx.runOnClient(mc->mc.setScreen(new net.minecraft.client.gui.screens.inventory.InventoryScreen(mc.player)));
  ctx.waitTicks(12);
  check(ctx.computeOnClient(mc->app.combatHud().owns(mc)),"Combat HUD owner stays active over inventory");
  Files.copy(ctx.takeScreenshot("awareness-inventory"),out.resolve("awareness-inventory.png"),StandardCopyOption.REPLACE_EXISTING);
  checkFoodTooltips(ctx,out);
  ctx.runOnClient(mc->mc.setScreen(null));
  ctx.waitFor(mc->!app.combatHud().owns(mc),40);
  results.put("combatHudRelayout","PASS: local client chat and inventory rendered with combat HUD, then returned to gameplay ownership");

  var indicator=app.hud().registry.get("attack");
  check(indicator.width(app.config().get(),app.state())==16&&indicator.height(app.config().get(),app.state())==4,
   "The default attack indicator matches the vanilla 16 by 4 sprite");
  ctx.runOnClient(mc->mc.player.setXRot(-90));
  ctx.waitFor(mc->mc.player.getAttackStrengthScale(0)>=1&&!(mc.hitResult instanceof net.minecraft.world.phys.EntityHitResult),80);
  ctx.waitTicks(4);
  Files.copy(ctx.takeScreenshot("awareness-charged-attack"),out.resolve("awareness-charged-attack.png"),StandardCopyOption.REPLACE_EXISTING);
  var remote=new java.util.concurrent.atomic.AtomicReference<ReplayP2ServerFixtures.Remote>();
  ctx.runOnClient(mc->{mc.player.setYRot(0);mc.player.setXRot(0);});
  world.getServer().runOnServer(server->{
   var p=server.getPlayerList().getPlayers().getFirst();
   remote.set(ReplayP2ServerFixtures.remote(server,p,2_000_100,99,p.getX(),p.getY(),p.getZ()+2.1,180,180));
  });
  ctx.waitFor(mc->mc.hitResult instanceof net.minecraft.world.phys.EntityHitResult hit&&hit.getEntity().getId()==remote.get().id()
      &&mc.player.getAttackStrengthScale(0)>=1,80);
  ctx.waitTicks(4);
  Files.copy(ctx.takeScreenshot("awareness-player-target"),out.resolve("awareness-player-target.png"),StandardCopyOption.REPLACE_EXISTING);
  results.put("chargedPlayerTarget","PASS: native crosshair acquired fixture player at full local attack cooldown");
  world.getServer().runOnServer(server->ReplayP2ServerFixtures.remove(server.getPlayerList().getPlayers().getFirst(),remote.get()));
  world.getServer().runOnServer(server->{
   var p=server.getPlayerList().getPlayers().getFirst();
   p.setHealth(20);p.getFoodData().setFoodLevel(20);p.getFoodData().setSaturation(5);
   p.connection.send(new net.minecraft.network.protocol.game.ClientboundSetHealthPacket(20,20,5));
   p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD,net.minecraft.world.item.ItemStack.EMPTY);
   p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST,net.minecraft.world.item.ItemStack.EMPTY);
   p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.LEGS,net.minecraft.world.item.ItemStack.EMPTY);
   p.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND,net.minecraft.world.item.ItemStack.EMPTY);
   p.getInventory().setItem(1,net.minecraft.world.item.ItemStack.EMPTY);
   p.removeAllEffects();
   server.getScoreboard().setDisplayObjective(net.minecraft.world.scores.DisplaySlot.LIST,null);
  });
  ctx.waitTicks(20);
  check(ctx.computeOnClient(mc->app.state().health>=19&&app.state().hunger>=19&&app.state().lowestDurability>.15f),"Three conditions recovered");
  Files.copy(ctx.takeScreenshot("awareness-clear"),out.resolve("awareness-clear.png"),StandardCopyOption.REPLACE_EXISTING);
  results.put("awareness","PASS: three real local-player conditions persist across 50 ticks and recover after server changes; screenshots of warning stack, food, effect and native TAB");
 }
 private void language(ClientGameTestContext ctx,String code,String apply){ctx.runOnClient(mc->{mc.getLanguageManager().setSelected(code);mc.options.languageCode=code;mc.reloadResourcePacks();});ctx.waitFor(mc->mc.getOverlay()==null&&net.minecraft.client.resources.language.I18n.get("expertpvp.apply").equals(apply),400);}
 private void localeChecks(ClientGameTestContext ctx,ExpertPvPClient app,Path out)throws Exception{
  for(String locale:List.of("en_us","ru_ru","en_us")){
   language(ctx,locale,locale.equals("en_us")?"Apply":"\u041f\u0440\u0438\u043c\u0435\u043d\u0438\u0442\u044c");
   check(ctx.computeOnClient(mc->dev.expertpvp.review.ReviewText.metric("estimated_accuracy_percent").equals(locale.equals("en_us")?"Accuracy, estimated":"\u0422\u043e\u0447\u043d\u043e\u0441\u0442\u044c, \u043e\u0446\u0435\u043d\u043a\u0430")),"Metric names follow a live language switch "+locale);
   for(String screen:List.of("music","colors","onboarding","library","storage")){
    ctx.runOnClient(mc->{switch(screen){
     case "music"->mc.setScreen(new dev.expertpvp.screens.MusicScreen(null,app));
     case "colors"->mc.setScreen(new dev.expertpvp.screens.ColorStudioScreen(null,app.config().get(),app.appearance().get(),dev.expertpvp.appearance.AppearanceTarget.global(),value->{}));
     case "onboarding"->{var session=dev.expertpvp.appearance.FirstRunCoordinator.begin(app.appearance().get(),app.config().get(),true,true,true);mc.setScreen(new dev.expertpvp.screens.FirstRunScreen(null,app.config().get(),app.appearance().get(),session,()->{},value->{}));}
     case "library"->app.openReplayLibrary(null);
     case "storage"->mc.setScreen(new dev.expertpvp.screens.ReplayStorageSettingsScreen(null,app));
    }});ctx.waitTicks(4);
    if(locale.equals("en_us"))check(ctx.computeOnClient(mc->mc.screen.children().stream().filter(child->child instanceof net.minecraft.client.gui.components.AbstractWidget).map(child->((net.minecraft.client.gui.components.AbstractWidget)child).getMessage().getString()).noneMatch(text->text.codePoints().anyMatch(c->c>=0x0400&&c<=0x04ff)||text.contains("expertpvp."))),"English widget labels: "+screen);
    Files.copy(ctx.takeScreenshot("locale-"+locale+"-"+screen),out.resolve("locale-"+locale+"-"+screen+".png"),StandardCopyOption.REPLACE_EXISTING);
   }
   ctx.runOnClient(mc->mc.setScreen(null));
  }
  results.put("locales","PASS: EN -> RU -> EN resource reload; dynamic metric names, music, Color Studio, onboarding, library and storage; English widget labels contain no Cyrillic or raw keys");
 }
 private void arenaProbe(ClientGameTestContext ctx,ExpertPvPClient app,Path out){
  try(var world=ctx.worldBuilder().create()){
   world.getClientWorld().waitForChunksRender();ctx.waitTicks(10);Files.createDirectories(out);
   ctx.runOnClient(mc->{app.config().get().musicEnabled=false;mc.getWindow().setWindowed(1280,720);mc.options.guiScale().set(2);mc.resizeDisplay();mc.setScreen(new dev.expertpvp.screens.ReplayPlayerScreen(null,app,Path.of(System.getProperty("expertpvp.arenaPath")),new dev.expertpvp.replay.model.EprjModel.Stamp(15_000_000,Long.MAX_VALUE,Long.MAX_VALUE)));});
   for(int i=0;i<60&&!ctx.computeOnClient(mc->((dev.expertpvp.screens.ReplayPlayerScreen)mc.screen).controller().diagnostics().state()==dev.expertpvp.replay.player.ReplayPlayerController.State.READY);i++)ctx.waitTicks(5);
   ctx.waitTicks(5);ctx.runOnClient(mc->((dev.expertpvp.screens.ReplayPlayerScreen)mc.screen).controller().paused(false));
   for(int i=0;i<3;i++){
    ctx.waitTicks(i==0?40:100);
    results.put("arenaStage"+i,ctx.computeOnClient(mc->{var p=(dev.expertpvp.screens.ReplayPlayerScreen)mc.screen;return "controller="+p.controller().diagnostics()+" origin="+p.renderOrigin()+" camera="+p.cameraSnapshot()+" geometry="+(p.geometry()==null?null:p.geometry().diagnostics())+" viewport="+(p.viewport()==null?null:p.viewport().diagnosticSnapshot());}));
    Files.copy(ctx.takeScreenshot("arena-probe-"+i),out.resolve("arena-probe-"+i+".png"),StandardCopyOption.REPLACE_EXISTING);
   }
   check(ctx.computeOnClient(mc->{var p=(dev.expertpvp.screens.ReplayPlayerScreen)mc.screen;return p.geometry().diagnostics().meshGeneration()<=4&&p.geometry().diagnostics().nativeBlockQuads()>10_000;}),"Combat metadata cannot repeatedly flush the arena meshes during playback");
   results.put("arenaPlayback","PASS: playing actual PvP Legacy arena; mesh generation <=4, native block quads >10000");
   ctx.runOnClient(mc->mc.screen.onClose());
  }catch(Exception failure){throw new RuntimeException(failure);}finally{try{Files.writeString(out.resolve("arena-results.json"),dev.expertpvp.config.ConfigManager.JSON.toJson(results));}catch(Exception failure){throw new RuntimeException(failure);}}
  ctx.runOnClient(mc->mc.setScreen(new net.minecraft.client.gui.screens.TitleScreen()));ctx.waitTicks(2);
 }
}
