package dev.expertpvp.test;

import dev.expertpvp.config.*;
import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.duel.lifecycle.LifecycleEvent;
import dev.expertpvp.modules.ModuleSettings;
import dev.expertpvp.replay.capture.platform.ClientCaptureHooks;
import dev.expertpvp.analytics.platform.CombatObservationHooks;
import dev.expertpvp.appearance.ControlRect;
import dev.expertpvp.screens.*;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.*;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import static dev.expertpvp.test.ReplayP4Evidence.*;

/** Fresh per-process game directory is supplied by the runner, before mod initialization. */
public final class ReplayP4StartupAcceptanceTest implements FabricClientGameTest {
    private final boolean legacy=Boolean.getBoolean("expertpvp.replayP4StartupLegacy");
    private final ReplayP4Evidence evidence=new ReplayP4Evidence(legacy?"replay-p4-startup-legacy":"replay-p4-startup");
    private ExpertPvPClient app;
    private TestSingleplayerContext world;

    @Override public void runTest(ClientGameTestContext ctx){
        if(!Boolean.getBoolean("expertpvp.replayP4Startup"))return;
        app=ExpertPvPClient.instance();
        try{
            evidence.report.put("compositionScope","Actual automatic main-menu bootstrap, native wizard controls, production apply callback, independent collectors in an actual local world. Fresh runDir/legacy config are prepared before initialization; no live user instance.");
            evidence.measured.put("legacyConfigExistedAtInitialization",app.legacyConfigExisted());
            ctx.runOnClient(mc->{mc.options.guiScale().set(2);mc.getWindow().setWindowed(1280,720);mc.options.pauseOnLostFocus=false;mc.options.enableVsync().set(false);mc.options.renderDistance().set(4);mc.options.simulationDistance().set(4);mc.resizeDisplay();});
            if(legacy){evidence.run("FIRST-08",()->legacy(ctx));evidence.run("FIRST-09",()->repeatCancel(ctx));}
            else{
                evidence.run("FIRST-01",()->welcome(ctx));
                evidence.run("FIRST-05",()->costs(ctx));
                evidence.run("FIRST-02",()->skip(ctx));
                world=ctx.worldBuilder().create();ctx.waitFor(mc->mc.player!=null&&mc.level!=null,600);world.getServer().runCommand("gamemode creative @a");
                evidence.run("FIRST-03",()->consent(ctx,true,false));
                evidence.run("FIRST-04",()->consent(ctx,false,true));
                evidence.run("FIRST-09",()->repeatCancel(ctx));
            }
        }catch(Throwable failure){evidence.report.put("fatal",failure.toString());}
        finally{
            try{ctx.runOnClient(mc->{mc.setScreen(null);if(app.duels().lifecycle().snapshot().active())app.duels().lifecycle().manualFinish(LifecycleEvent.Outcome.UNKNOWN);var next=app.moduleSettings().get();next.analyticsEnabled=next.recordingEnabled=next.autoOpenReview=false;app.applyModuleSettings(next);});ctx.waitFor(mc->!app.matchModules().recording().busy(),600);}catch(Throwable failure){evidence.measured.put("cleanupFailure",failure.toString());}
            if(world!=null)world.close();evidence.finish();
        }
        check(!"FAIL".equals(evidence.report.get("status")),"P4 startup checks failed: "+evidence.directory.resolve("results.json"));
    }
    private FirstRunScreen current(ClientGameTestContext ctx){return ctx.computeOnClient(mc->{check(mc.screen instanceof FirstRunScreen,"Expected actual wizard, got "+mc.screen);return(FirstRunScreen)mc.screen;});}
    private void click(ClientGameTestContext ctx,FirstRunScreen screen,String id){ReplayP4Evidence.click(ctx,ctx.computeOnClient(mc->Objects.requireNonNull(screen.controls().get(id),id)));}
    private void step(ClientGameTestContext ctx,FirstRunScreen screen,int target){while(ctx.computeOnClient(mc->screen.step())<target)click(ctx,screen,"next");}
    private void welcome(ClientGameTestContext ctx)throws Exception{
        ctx.waitFor(mc->mc.screen instanceof FirstRunScreen,500);check(!app.legacyConfigExisted(),"Fresh instance unexpectedly had legacy config");
        check(ctx.computeOnClient(mc->mc.level==null&&mc.player==null),"Automatic wizard appeared in live gameplay");
        var settings=ctx.computeOnClient(mc->app.moduleSettings().get());check(!settings.analyticsEnabled&&!settings.recordingEnabled,"Fresh defaults enabled collectors");
        check(current(ctx).step()==0,"Automatic startup skipped welcome");evidence.shot(ctx,"first-run-actual-automatic-main-menu");
    }
    private void costs(ClientGameTestContext ctx)throws Exception{var screen=current(ctx);step(ctx,screen,5);check(!screen.session().analytics()&&!screen.session().recording(),"Collectors enabled before consent");evidence.shot(ctx,"first-run-actual-costs-before-consent");}
    private void skip(ClientGameTestContext ctx)throws Exception{
        var before=ctx.computeOnClient(mc->ConfigManager.JSON.toJson(app.config().get()));var screen=current(ctx);click(ctx,screen,"skip");
        check(ctx.computeOnClient(mc->mc.screen instanceof TitleScreen),"Skip failed to return to main menu");var settings=ctx.computeOnClient(mc->app.moduleSettings().get());
        check(!settings.analyticsEnabled&&!settings.recordingEnabled,"Skip opted in");check(ctx.computeOnClient(mc->app.appearance().get().onboarding().skipped()),"Skip state was not applied by the production callback");
        check(before.equals(ctx.computeOnClient(mc->ConfigManager.JSON.toJson(app.config().get()))),"Skip reset or changed HUD configuration");ctx.waitTicks(10);check(ctx.computeOnClient(mc->!(mc.screen instanceof FirstRunScreen)),"Skipped wizard automatically reopened");persisted(ctx,"skipped");evidence.shot(ctx,"first-run-actual-skip-keeps-collectors-off");
    }
    private FirstRunScreen fromSettings(ClientGameTestContext ctx){
        ctx.runOnClient(mc->mc.setScreen(new SettingsScreen(mc.screen,app)));var screen=ctx.computeOnClient(mc->mc.screen);
        ControlRect rect=ctx.computeOnClient(mc->{var widget=screen.children().stream().filter(child->child instanceof AbstractWidget control&&control.getMessage().getString().equals("Пройти знакомство с модом")).map(AbstractWidget.class::cast).findFirst().orElseThrow();return new ControlRect(widget.getX(),widget.getY(),widget.getWidth(),widget.getHeight());});
        ReplayP4Evidence.click(ctx,rect);return current(ctx);
    }
    private void settled(ClientGameTestContext ctx){ctx.waitFor(mc->{var d=app.matchModules().diagnostics();return !app.matchModules().recording().busy()&&d.summariesPending()==0&&d.segmentsPending()==0;},600);}
    private void consent(ClientGameTestContext ctx,boolean analytics,boolean recording)throws Exception{
        settled(ctx);var screen=fromSettings(ctx);step(ctx,screen,5);
        if(screen.session().analytics()!=analytics)click(ctx,screen,"analytics");if(screen.session().recording()!=recording)click(ctx,screen,"recording");
        var old=ctx.computeOnClient(mc->app.moduleSettings().get());check(old.analyticsEnabled!=analytics||old.recordingEnabled!=recording,"Fixture did not change actual independent consent");
        step(ctx,screen,6);if(screen.session().autoOpenReview())click(ctx,screen,"review-auto");step(ctx,screen,7);click(ctx,screen,"apply");
        var applied=ctx.computeOnClient(mc->app.moduleSettings().get());check(applied.analyticsEnabled==analytics&&applied.recordingEnabled==recording,"Production callback applied wrong consent");
        ctx.runOnClient(mc->{mc.setScreen(null);app.duels().lifecycle().manualStart();});ctx.waitTicks(5);
        if(recording)ctx.waitFor(mc->app.matchModules().recording().active(),600);
        var actual=ctx.computeOnClient(mc->app.matchModules().diagnostics());check(actual.analytics()==analytics&&actual.recording()==recording,"Real collectors do not follow wizard opt-ins");
        check(ctx.computeOnClient(mc->CombatObservationHooks.active()),"Selected module did not install its actual native observer");check(ctx.computeOnClient(mc->ClientCaptureHooks.active())==recording,"Analytics-only created a world recorder or recording failed");
        evidence.measured.put(analytics?"analyticsOnlyActual":"recordingOnlyActual",Map.of("settings",applied,"diagnostics",actual,"captureHook",recording,"actualLocalWorld",true));
        ctx.runOnClient(mc->app.openFirstRun(null,false));check(ctx.computeOnClient(mc->!(mc.screen instanceof FirstRunScreen)),"Wizard opened during an active match");
        ctx.runOnClient(mc->app.duels().lifecycle().manualFinish(LifecycleEvent.Outcome.UNKNOWN));settled(ctx);
        // The persisted consent is independently checked, rather than equating in-memory application with durability.
        ctx.waitFor(mc->{try{var json=ConfigManager.readObject(app.moduleSettings().file());return json.get("analyticsEnabled").getAsBoolean()==analytics&&json.get("recordingEnabled").getAsBoolean()==recording;}catch(Exception waiting){return false;}},400);
        persisted(ctx,analytics?"analytics-only":"recording-only");
        evidence.shot(ctx,analytics?"first-run-real-analytics-only-closed":"first-run-real-recording-only-closed");
    }
    private void repeatCancel(ClientGameTestContext ctx)throws Exception{
        var before=ctx.computeOnClient(mc->ConfigManager.JSON.toJson(app.config().get()));var modules=ctx.computeOnClient(mc->app.moduleSettings().get());var appearance=ctx.computeOnClient(mc->app.appearance().get());
        var screen=fromSettings(ctx);step(ctx,screen,5);click(ctx,screen,"analytics");click(ctx,screen,"recording");click(ctx,screen,"skip");
        check(before.equals(ctx.computeOnClient(mc->ConfigManager.JSON.toJson(app.config().get()))),"Repeated tutorial cancel changed HUD");var after=ctx.computeOnClient(mc->app.moduleSettings().get());check(modules.analyticsEnabled==after.analyticsEnabled&&modules.recordingEnabled==after.recordingEnabled&&modules.autoOpenReview==after.autoOpenReview&&modules.retention==after.retention,"Repeated tutorial cancel lost independent preferences");
        check(appearance.equals(ctx.computeOnClient(mc->app.appearance().get())),"Repeated tutorial cancel changed appearance");evidence.shot(ctx,"first-run-actual-settings-repeat-cancel-preserves-values");
    }
    private void legacy(ClientGameTestContext ctx)throws Exception{
        ctx.waitFor(mc->mc.screen instanceof TitleScreen&&mc.getOverlay()==null,500);ctx.waitTicks(20);check(app.legacyConfigExisted(),"Legacy fixture was not present before initialization");check(ctx.computeOnClient(mc->mc.screen instanceof TitleScreen),"Upgrade forced a wizard");
        var config=ctx.computeOnClient(mc->app.config().get());var health=config.widgets.get("health");check(!config.hudEnabled&&config.theme==ClientConfig.Theme.CLASSIC&&config.accent==0x123456&&config.secondaryAccent==0x654321&&Math.abs(health.scale-.77)<.0001&&Math.abs(health.x+.12)<.0001&&Math.abs(health.y+.08)<.0001&&health.layer==13,"Upgrade reset seeded 0.2.3 HUD/theme");
        var settings=ctx.computeOnClient(mc->app.moduleSettings().get());check(!settings.analyticsEnabled&&!settings.recordingEnabled,"Upgrade silently opted in");evidence.shot(ctx,"first-run-legacy-no-forced-wizard");
    }
    private void persisted(ClientGameTestContext ctx,String label)throws Exception{
        ctx.waitFor(mc->{try{
            var appearance=dev.expertpvp.appearance.AppearanceCodec.decode(Files.readString(app.appearance().file()));
            var config=ConfigManager.JSON.fromJson(ConfigManager.readObject(app.config().directory().resolve("config.json")),ClientConfig.class);config.validate();
            var modules=ConfigManager.JSON.fromJson(ConfigManager.readObject(app.moduleSettings().file()),ModuleSettings.class);modules.validate();
            return appearance.equals(app.appearance().get())&&ConfigManager.JSON.toJson(config).equals(ConfigManager.JSON.toJson(app.config().get()))&&ConfigManager.JSON.toJson(modules).equals(ConfigManager.JSON.toJson(app.moduleSettings().get()));
        }catch(Exception waiting){return false;}},400);
        var proofs=new ArrayList<Map<String,Object>>();
        for(Path source:List.of(app.config().directory().resolve("config.json"),app.appearance().file(),app.moduleSettings().file())){
            byte[] bytes=Files.readAllBytes(source);check(bytes.length<=1024*1024,"Config proof unexpectedly exceeds its source limit");String relative="config/"+label+"/"+source.getFileName();Path destination=evidence.directory.resolve(relative);Files.createDirectories(destination.getParent());Files.write(destination,bytes);String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));check(Arrays.equals(bytes,Files.readAllBytes(source)),"Configuration changed while proof was copied");proofs.add(Map.of("file",relative,"bytes",bytes.length,"sha256",hash));evidence.artifacts.add(relative);
        }
        evidence.measured.put("persisted-"+label,proofs);evidence.save();
    }
}
