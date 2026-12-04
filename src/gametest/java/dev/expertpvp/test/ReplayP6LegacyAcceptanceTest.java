package dev.expertpvp.test;

import com.google.gson.*;
import dev.expertpvp.config.*;
import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.duel.*;
import dev.expertpvp.screens.*;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.*;
import net.minecraft.client.KeyMapping;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import org.lwjgl.glfw.GLFW;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** Exact old QA snapshot migration portion. Existing broad HUD/Studio regression remains a separate actor. */
public final class ReplayP6LegacyAcceptanceTest implements FabricClientGameTest {
    private static final List<String> INPUTS=List.of("config.json","duel-servers.json","keybindings-v2.json","profiles/expert-glass.json","profiles/minimal.json","profiles/classic.json","options.txt");
    private final ReplayP6Evidence evidence=new ReplayP6Evidence("replay-p6-legacy");
    private final Map<String,Map<String,Object>> portions=new LinkedHashMap<>();
    private final Map<String,String> inputHashes=new LinkedHashMap<>();
    private final Map<String,byte[]> originals=new LinkedHashMap<>();
    private ExpertPvPClient app;
    private Path snapshot;
    private int comparedLeaves;
    @Override public void runTest(ClientGameTestContext ctx){
        if(!Boolean.getBoolean("expertpvp.replayP6Legacy"))return;
        for(String id:List.of("BASE-03","BASE-06","BASE-07"))portions.put(id,new LinkedHashMap<>(Map.of("status","NOT_RUN","scope","Assigned legacy portion has not executed")));
        evidence.measured.put("legacyBasePortions",portions);evidence.report.put("gateAcceptanceClaimed",false);
        evidence.report.put("scope","Actual frozen 0.2.3 QA config/preset/options bytes seeded before initialization. All old config leaves and startup bindings are compared before this actor changes preferences. This is not a personal-user-profile scan; physical audio acceptance remains separate.");
        TestSingleplayerContext world=null;DuelProfiles originalProfiles=null;ClientConfig originalConfig=null;
        try{
            app=ExpertPvPClient.instance();snapshot=Path.of(System.getProperty("expertpvp.p6.legacySnapshot")).toAbsolutePath().normalize();
            require(Files.isDirectory(snapshot,LinkOption.NOFOLLOW_LINKS),"Immutable legacy snapshot directory missing");
            ctx.waitFor(mc->ReplayP6LegacyStartupProbe.snapshot()!=null||!ReplayP6LegacyStartupProbe.failure().isEmpty(),300);
            require(ReplayP6LegacyStartupProbe.failure().isEmpty(),"Startup probe failed: "+ReplayP6LegacyStartupProbe.failure());
            require(ReplayP6LegacyStartupProbe.snapshot()!=null,"Client initializer not wired before GameTest reset");
            preserveInputs();passPortion("BASE-03","Seven exact old QA config/preset/marker/options files copied and SHA-verified before actor changes; broader preflight16-file snapshot remains separate.");
            verifyInitial(ctx);passPortion("BASE-07","All old config/preset leaves and all frozen options key bindings preserved at startup; schema1 duel profiles have an exact-byte backup. Native hotkey functionality follows separately.");
            originalConfig=ctx.computeOnClient(mc->ConfigManager.copy(app.config().get()));originalProfiles=ctx.computeOnClient(mc->DuelWorkspace.copy(app.duelWorkspace().config()));
            ctx.runOnClient(mc->{mc.getWindow().setWindowed(1280,720);mc.options.guiScale().set(2);mc.options.pauseOnLostFocus=false;mc.options.enableVsync().set(false);mc.resizeDisplay();});
            evidence.shot(ctx,"legacy-initial-menu-no-forced-wizard");
            require(ctx.computeOnClient(mc->!(mc.screen instanceof FirstRunScreen)),"Upgrade forced onboarding over old config");
            world=ctx.worldBuilder().create();world.getClientWorld().waitForChunksRender();ctx.waitTicks(8);
            hotkeys(ctx);evidence.measured.put("nativeHotkeys","Actual F6 settings/F7 editor/F9 legacy text recorder/F10 text marker; no EPRJ recorder or analytics consumer activated");
            var moduleSettings=ctx.computeOnClient(mc->app.moduleSettings().get());require(!moduleSettings.analyticsEnabled&&!moduleSettings.recordingEnabled,"Legacy upgrade opted in before notification test");
            notifications(ctx,world);passPortion("BASE-06","Real SYSTEM accepted preparation packets produce two independent old notifications before first rounds, suppress duplicates/countdown/first-round repeats; Analytics and Recording remain OFF. Sound-disabled visual route does not claim hardware audibility.");
            evidence.run("COMP-07",()->{
                verifyNoConsumers(ctx);verifyFrozenInputs();
                require(ctx.computeOnClient(mc->app.hud().registry.all().size())==9,"Old nine-widget registry lost entries");
                evidence.measured.put("COMP-07-scope","Exact-snapshot/preset/keybind/legacy-recorder/consecutive-alert portion only. Broader Armor/Health/Effects/CPS/layout/editor/themes/language checks remain in existing native ClientAcceptanceTest+DuelStudioAcceptanceTest.");
            });
            portions.get("BASE-07").put("nativeHotkeysExercised",true);
        }catch(Throwable error){evidence.report.put("fatal",error.toString());var stack=new java.io.StringWriter();error.printStackTrace(new java.io.PrintWriter(stack));evidence.report.put("fatalStack",stack.toString());}
        finally{
            DuelProfiles restoreProfiles=originalProfiles;ClientConfig restoreConfig=originalConfig;
            try{if(app!=null)ctx.runOnClient(mc->{app.pulse().clear();if(app.recorder().active())app.recorder().stop("P6 legacy cleanup");if(restoreProfiles!=null)app.duels().configure(restoreProfiles);if(restoreConfig!=null)app.config().get().duelEnabled=restoreConfig.duelEnabled;mc.setScreen(null);});}catch(Throwable error){evidence.measured.put("cleanupFailure",error.toString());}
            if(world!=null)world.close();evidence.finish();
        }
        require(!"FAIL".equals(evidence.report.get("status")),"P6 legacy portion failed: "+evidence.directory.resolve("results.json"));
    }
    private void preserveInputs()throws Exception{
        var rows=new ArrayList<Map<String,Object>>();
        for(String relative:INPUTS){Path source=snapshot.resolve(relative).normalize();require(source.startsWith(snapshot)&&Files.isRegularFile(source,LinkOption.NOFOLLOW_LINKS),"Missing ordinary old snapshot input "+relative);byte[] bytes=Files.readAllBytes(source);require(bytes.length<=ConfigManager.MAX_BYTES,"Legacy input too large");String sha=sha(bytes);originals.put(relative,bytes);inputHashes.put(relative,sha);Path copy=evidence.directory.resolve("inputs").resolve(relative);Files.createDirectories(copy.getParent());Files.write(copy,bytes);require(sha(Files.readAllBytes(source)).equals(sha),"Immutable old snapshot changed while copied");rows.add(Map.of("source",source.toString(),"file","inputs/"+relative,"bytes",bytes.length,"sha256",sha));}
        evidence.measured.put("frozenOriginalInputs",rows);evidence.measured.put("personalUserProfilesRead",false);
    }
    private void verifyInitial(ClientGameTestContext ctx)throws Exception{
        var startup=ReplayP6LegacyStartupProbe.snapshot();require(startup.clientOwner(),"Startup probe did not run on client owner");
        JsonObject expected=json(originals.get("config.json"));compare(expected,JsonParser.parseString(startup.configJson()),"startup-config");
        compare(expected,ctx.computeOnClient(mc->ConfigManager.JSON.toJsonTree(app.config().get())),"live-config-before-actor-mutations");
        JsonObject expectedDuels=json(originals.get("duel-servers.json")).deepCopy();require(expectedDuels.get("schemaVersion").getAsInt()==1,"Original fixture is not the frozen schema1 duel profile");expectedDuels.addProperty("schemaVersion",2);
        compare(expectedDuels,ctx.computeOnClient(mc->ConfigManager.JSON.toJsonTree(app.duelWorkspace().config())),"duel-schema1-to2-only-version-change-old-leaves");
        for(String relative:INPUTS)if(relative.startsWith("profiles/")){
            String name=Path.of(relative).getFileName().toString().replace(".json","");JsonElement loaded=ctx.computeOnClient(mc->ConfigManager.JSON.toJsonTree(app.profiles().load(name)));
            compare(json(originals.get(relative)),loaded,"preset/"+name);
            Path live=app.config().directory().resolve(relative);require(sha(Files.readAllBytes(live)).equals(inputHashes.get(relative)),"Initialization overwrote old preset "+relative);
        }
        Path marker=app.config().directory().resolve("keybindings-v2.json");require(sha(Files.readAllBytes(marker)).equals(inputHashes.get("keybindings-v2.json")),"Existing keybinding migration marker overwritten");
        var expectedBindings=new TreeMap<String,String>();for(String line:new String(originals.get("options.txt"),StandardCharsets.UTF_8).split("\\R"))if(line.startsWith("key_")){int colon=line.indexOf(':');require(colon>4,"Malformed frozen options binding");expectedBindings.put(line.substring(4,colon),line.substring(colon+1));}
        require(!expectedBindings.isEmpty(),"Frozen options contained no bindings");for(var binding:expectedBindings.entrySet())require(Objects.equals(startup.bindings().get(binding.getKey()),binding.getValue()),"Startup binding lost: "+binding);
        for(var entry:Map.of("settings","key.keyboard.f6","editor","key.keyboard.f7","record","key.keyboard.f9","marker","key.keyboard.f10").entrySet())require(entry.getValue().equals(expectedBindings.get("key.expertpvp."+entry.getKey())),"Actual old fixture has unexpected hotkey "+entry.getKey());
        var liveBindings=ctx.computeOnClient(mc->{var result=new TreeMap<String,String>();for(KeyMapping key:mc.options.keyMappings)result.put(key.getName(),key.saveString());return result;});
        for(var entry:expectedBindings.entrySet())if(entry.getKey().startsWith("key.expertpvp."))require(entry.getValue().equals(liveBindings.get(entry.getKey())),"GameTest reset changed mod hotkey "+entry.getKey());
        Path backups=app.config().directory().resolve("backups");boolean exactBackup=false;
        if(Files.isDirectory(backups))try(var files=Files.list(backups)){var paths=files.filter(path->path.getFileName().toString().startsWith("duel-servers.")).limit(257).toList();require(paths.size()<=256,"Unbounded legacy backup fixture");for(Path path:paths)if(Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)&&sha(Files.readAllBytes(path)).equals(inputHashes.get("duel-servers.json")))exactBackup=true;}
        require(exactBackup,"Schema1 duel profile migration lacks exact old-byte backup");
        evidence.measured.put("initialMigration",Map.of("comparedLegacyLeaves",comparedLeaves,"oldWidgetIds",expected.getAsJsonObject("widgets").keySet(),"presetNames",List.of("expert-glass","minimal","classic"),"startup",startup,"allOldBindingsCompared",expectedBindings.size(),"exactDuelSchema1Backup",true));
        verifyNoConsumers(ctx);
    }
    private void hotkeys(ClientGameTestContext ctx)throws Exception{
        ctx.runOnClient(mc->mc.setScreen(null));ctx.getInput().pressKey(GLFW.GLFW_KEY_F6);ctx.waitFor(mc->mc.screen instanceof SettingsScreen,100);evidence.shot(ctx,"old-options-f6-settings-preserved");ctx.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);ctx.waitFor(mc->mc.screen==null,100);
        ctx.getInput().pressKey(GLFW.GLFW_KEY_F7);ctx.waitFor(mc->mc.screen instanceof HudEditorScreen,100);evidence.shot(ctx,"old-options-f7-editor-preserved");ctx.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);ctx.waitFor(mc->mc.screen==null,100);
        ctx.getInput().pressKey(GLFW.GLFW_KEY_F9);ctx.waitFor(mc->app.recorder().active(),100);ctx.getInput().pressKey(GLFW.GLFW_KEY_F10);ctx.waitFor(mc->app.recorder().current().rows.stream().anyMatch(row->row.source==DuelEvent.Source.MARKER),100);
        verifyNoConsumers(ctx);ctx.getInput().pressKey(GLFW.GLFW_KEY_F9);ctx.waitFor(mc->!app.recorder().active()&&mc.screen instanceof DuelTimelineScreen,100);require(ctx.computeOnClient(mc->app.recorder().last().rows.stream().anyMatch(row->row.source==DuelEvent.Source.MARKER)),"F10 marker absent from old text recording");evidence.shot(ctx,"old-options-f9-f10-text-studio-preserved");ctx.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);ctx.waitFor(mc->mc.screen instanceof DuelStudioScreen,100);ctx.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);ctx.waitFor(mc->mc.screen==null,100);
    }
    private void notifications(ClientGameTestContext ctx,TestSingleplayerContext world)throws Exception{
        ctx.runOnClient(mc->{var profiles=DuelWorkspace.copy(app.duelWorkspace().config());var p=profiles.servers.getFirst();p.addresses=new ArrayList<>(List.of("singleplayer"));p.notification.sound=false;p.notification.visual=true;p.notification.rounds=false;p.notification.notifyAt=ServerDuelProfile.NotifyAt.ACCEPTED;p.notification.durationMillis=1500;app.config().get().duelEnabled=true;app.duels().configure(profiles);app.duels().lifecycle().connect("singleplayer",mc.player.getUUID(),mc.player.getName().getString());app.pulse().clear();});
        int before=ctx.computeOnClient(mc->app.notifications().triggered());say(world,"You can use \"/leave\" to leave the game.\nYou have 10 seconds to leave before statistics are counted.");
        ctx.waitFor(mc->app.notifications().triggered()==before+1,100);require(ctx.computeOnClient(mc->app.duels().machine().state()==DuelStateMachine.State.PREPARING&&app.pulse().active()),"Old preparation alert did not start native pulse before Round1");UUID first=ctx.computeOnClient(mc->app.duels().lifecycle().snapshot().matchId());evidence.shot(ctx,"old-accepted-first-native-pulse");
        say(world,"Game is starting in 3 seconds.");say(world,"Round 1 has started.");say(world,"Round 1 has started.");ctx.waitFor(mc->app.duels().machine().state()==DuelStateMachine.State.ACTIVE,100);require(ctx.computeOnClient(mc->app.notifications().triggered()==before+1),"Countdown/round duplicate emitted another preparation alert");
        say(world,"You can use \"/leave\" to leave the game.");ctx.waitFor(mc->app.notifications().triggered()==before+2,100);UUID second=ctx.computeOnClient(mc->app.duels().lifecycle().snapshot().matchId());require(!first.equals(second),"Consecutive accepted match reused old identity");require(ctx.computeOnClient(mc->app.duels().machine().state()==DuelStateMachine.State.PREPARING&&app.pulse().active()),"Second old preparation did not notify");evidence.shot(ctx,"old-accepted-second-native-pulse");
        say(world,"You can use \"/leave\" to leave the game.");ctx.waitTicks(4);require(ctx.computeOnClient(mc->app.notifications().triggered()==before+2),"Duplicate preparation bypassed suppression");verifyNoConsumers(ctx);
        evidence.measured.put("oldConsecutiveNativeNotifications",Map.of("triggeredBefore",before,"triggeredAfter",before+2,"firstMatch",first,"secondMatch",second,"signalSource","Actual controlled integrated-server SYSTEM packets","soundEnabled",false,"physicalAudioClaimed",false,"modules",ctx.computeOnClient(mc->app.matchModules().diagnostics())));
    }
    private void verifyNoConsumers(ClientGameTestContext ctx){var settings=ctx.computeOnClient(mc->app.moduleSettings().get());var d=ctx.computeOnClient(mc->app.matchModules().diagnostics());require(!settings.analyticsEnabled&&!settings.recordingEnabled&&!d.analytics()&&!d.recording()&&!d.observer()&&d.collectorsCreated()==0&&d.metricRuns()==0,"Legacy activity enabled/created independent consumers");}
    private void verifyFrozenInputs()throws Exception{for(var entry:inputHashes.entrySet())require(sha(Files.readAllBytes(snapshot.resolve(entry.getKey()))).equals(entry.getValue()),"Frozen source changed: "+entry.getKey());}
    private void passPortion(String id,String scope){portions.get(id).put("status","PASS_EXECUTED_PORTION");portions.get(id).put("scope",scope);evidence.save();}
    private void compare(JsonElement expected,JsonElement actual,String path){
        if(expected.isJsonNull()){require(actual==null||actual.isJsonNull(),"Legacy null changed: "+path);comparedLeaves++;return;}
        require(actual!=null&&!actual.isJsonNull(),"Legacy field lost: "+path);
        if(expected.isJsonObject()){require(actual.isJsonObject(),"Legacy object changed: "+path);for(var entry:expected.getAsJsonObject().entrySet())compare(entry.getValue(),actual.getAsJsonObject().get(entry.getKey()),path+"."+entry.getKey());return;}
        if(expected.isJsonArray()){require(actual.isJsonArray()&&expected.getAsJsonArray().size()==actual.getAsJsonArray().size(),"Legacy list changed: "+path);for(int i=0;i<expected.getAsJsonArray().size();i++)compare(expected.getAsJsonArray().get(i),actual.getAsJsonArray().get(i),path+"["+i+"]");return;}
        var e=expected.getAsJsonPrimitive();require(actual.isJsonPrimitive(),"Legacy scalar changed: "+path);var a=actual.getAsJsonPrimitive();
        if(e.isNumber()){require(a.isNumber(),"Legacy number type changed: "+path);String text=e.getAsString();if(text.matches("-?[0-9]+"))require(e.getAsLong()==a.getAsLong(),"Legacy integer changed: "+path);else require(Math.abs(e.getAsDouble()-a.getAsDouble())<=1e-6,"Legacy float changed: "+path);}else require(e.equals(a),"Legacy value changed: "+path+" expected "+e+" actual "+a);comparedLeaves++;
    }
    private static JsonObject json(byte[] bytes){return JsonParser.parseString(new String(bytes,StandardCharsets.UTF_8)).getAsJsonObject();}
    private static String sha(byte[] bytes)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
    private static void say(TestSingleplayerContext world,String text){world.getServer().runOnServer(server->server.getPlayerList().getPlayers().getFirst().connection.send(new ClientboundSystemChatPacket(Component.literal(text),false)));}
    private static void require(boolean value,String message){if(!value)throw new AssertionError(message);}
}
