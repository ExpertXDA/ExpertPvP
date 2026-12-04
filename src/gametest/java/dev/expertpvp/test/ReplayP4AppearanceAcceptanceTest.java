package dev.expertpvp.test;

import dev.expertpvp.appearance.*;
import dev.expertpvp.appearance.AppearanceState.*;
import dev.expertpvp.config.*;
import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.duel.*;
import dev.expertpvp.screens.*;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import org.lwjgl.glfw.GLFW;
import javax.imageio.ImageIO;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static dev.expertpvp.test.ReplayP4Evidence.*;

/** Actual native appearance transactions. Automatic startup/global app integration have separate evidence. */
public final class ReplayP4AppearanceAcceptanceTest implements FabricClientGameTest {
    private final ReplayP4Evidence evidence=new ReplayP4Evidence("replay-p4-appearance");
    private final AtomicReference<AppearanceState> applied=new AtomicReference<>();
    private final AtomicInteger applyCalls=new AtomicInteger();
    private ClientConfig config;
    private ExpertPvPClient app;

    @Override public void runTest(ClientGameTestContext ctx) {
        if(!Boolean.getBoolean("expertpvp.replayP4Appearance"))return;
        app=ExpertPvPClient.instance();config=ctx.computeOnClient(mc->ConfigManager.copy(app.config().get()));
        String clipboard=ctx.computeOnClient(mc->mc.keyboardHandler.getClipboard());
        try{
            ctx.runOnClient(mc->{mc.options.guiScale().set(2);mc.getWindow().setWindowed(1280,720);mc.options.pauseOnLostFocus=false;mc.options.enableVsync().set(false);mc.resizeDisplay();});
            evidence.report.put("compositionScope","Production ColorStudio/FirstRun screens with real Fabric input and immutable transactions. FIRST01/08 automatic bootstrap and actual module activation/global five-screen theme propagation are not claimed by a manually opened wizard.");
            evidence.save();
            evidence.run("THEME-05",()->wheel(ctx));
            evidence.run("THEME-06",()->rgb(ctx));
            evidence.run("THEME-07",()->hexAlpha(ctx));
            evidence.run("THEME-08",()->invalidHex(ctx));
            evidence.run("THEME-09",()->gradient(ctx));
            evidence.run("THEME-10",()->undo(ctx));
            evidence.run("THEME-11",()->reset(ctx));
            evidence.run("THEME-12",()->invalidImport(ctx));
            evidence.run("THEME-13",()->contrast(ctx));
            evidence.run("FIRST-06",()->demoDrag(ctx));
            wizardConsentSubchecks(ctx);
            if(Boolean.getBoolean("expertpvp.p4AudioSidecar"))evidence.run("FIRST-07",()->sound(ctx));
            else evidence.measured.put("FIRST-07","NOT_RUN: actual output-loopback sidecar not enabled; no waveform fabricated");
            visualSweep(ctx);
        }catch(Throwable failure){evidence.report.put("fatal",failure.toString());}
        finally{
            ctx.runOnClient(mc->{mc.setScreen(null);mc.keyboardHandler.setClipboard(clipboard);});
            evidence.finish();
        }
        check(!evidence.report.containsKey("fatal")&&!"FAIL".equals(evidence.report.get("status")),"P4 appearance native checks failed: "+evidence.directory.resolve("results.json"));
    }

    private static AppearanceState initial(){return AppearanceState.defaults().withPatch(AppearanceTarget.global(),Patch.empty().color(Token.ACCENT1,0xFF00FF00));}
    private ColorStudioScreen studio(ClientGameTestContext ctx,AppearanceState initial,AppearanceTarget target){
        applied.set(null);applyCalls.set(0);
        var screen=ctx.computeOnClient(mc->{var created=new ColorStudioScreen(null,config,initial,target,state->{applied.set(state);applyCalls.incrementAndGet();});mc.setScreen(created);return created;});
        ctx.waitTicks(3);return screen;
    }
    private static ControlRect rect(ClientGameTestContext ctx,ColorStudioScreen screen,String id){return ctx.computeOnClient(mc->Objects.requireNonNull(screen.controls().get(id),id));}
    private static ControlRect rect(ClientGameTestContext ctx,FirstRunScreen screen,String id){return ctx.computeOnClient(mc->Objects.requireNonNull(screen.controls().get(id),id));}
    private static void click(ClientGameTestContext ctx,ColorStudioScreen screen,String id){ReplayP4Evidence.click(ctx,rect(ctx,screen,id));}
    private static void click(ClientGameTestContext ctx,FirstRunScreen screen,String id){ReplayP4Evidence.click(ctx,rect(ctx,screen,id));}
    private static void text(ClientGameTestContext ctx,ColorStudioScreen screen,String id,String value){replaceText(ctx,rect(ctx,screen,id),value);}
    private static int accent(ClientGameTestContext ctx,ColorStudioScreen screen){return ctx.computeOnClient(mc->ThemeEngine.resolve(screen.editor().state(),new ClientConfig(),screen.editor().target().serverId(),screen.editor().target().windowId(),screen.editor().target().widgetId()).color(Token.ACCENT1));}
    private static void close(ClientGameTestContext ctx){ctx.runOnClient(mc->mc.setScreen(null));ctx.waitTick();}
    private void fields(ClientGameTestContext ctx,ColorStudioScreen screen,String label){
        evidence.measured.put(label,ctx.computeOnClient(mc->Map.of("values",screen.inputValues(),"focused",Objects.toString(screen.focusedInput(),"none"),"trace",screen.inputTrace(),"actualColor",ThemeColor.argb(ThemeEngine.resolve(screen.editor().state(),config,screen.editor().target().serverId(),screen.editor().target().windowId(),screen.editor().target().widgetId()).color(Token.ACCENT1)).hex(),"validation",screen.validation())));
    }

    private void wheel(ClientGameTestContext ctx)throws Exception{
        var screen=studio(ctx,initial(),AppearanceTarget.global());
        var wheel=rect(ctx,screen,"hue-wheel");
        ReplayP4Evidence.click(ctx,new ControlRect(wheel.x()+wheel.width()-8,wheel.centerY()-1,2,2));
        var sv=rect(ctx,screen,"sv-area");
        ReplayP4Evidence.click(ctx,new ControlRect(sv.x()+sv.width()-2,sv.y(),2,2));
        int color=accent(ctx,screen);
        check((color>>16&255)>=248&&(color>>8&255)<=8&&(color&255)<=8,"Native hue/SV inputs failed the independent red endpoint");
        evidence.measured.put("hsvWheelRed",ThemeColor.argb(color).hex());evidence.shot(ctx,"color-hsv-wheel-native-red");close(ctx);
    }
    private void rgb(ClientGameTestContext ctx)throws Exception{
        var screen=studio(ctx,initial(),AppearanceTarget.global());int[] values={18,52,86,128};
        for(int channel=0;channel<4;channel++){text(ctx,screen,"rgba-"+channel,Integer.toString(values[channel]));fields(ctx,screen,"rgb-input-"+channel);}
        evidence.shot(ctx,"color-rgba-18-52-86-128");
        check(accent(ctx,screen)==0x80123456,"Native RGB/A fields disagree with literal RGBA");
        close(ctx);
    }
    private void hexAlpha(ClientGameTestContext ctx)throws Exception{
        var screen=studio(ctx,initial(),AppearanceTarget.global());text(ctx,screen,"hex","#12345680");
        fields(ctx,screen,"hex-alpha-input");evidence.shot(ctx,"color-hex-alpha-checkerboard");
        check(accent(ctx,screen)==0x80123456,"Native HEX interpreted alpha in the wrong order");
        var swatch=rect(ctx,screen,"color-preview");
        int[] pixel=ctx.computeOnClient(mc->new int[]{(swatch.centerX()*mc.getWindow().getScreenWidth()/mc.screen.width),(swatch.centerY()*mc.getWindow().getScreenHeight()/mc.screen.height)});
        var image=ImageIO.read(evidence.directory.resolve("screenshots/color-hex-alpha-checkerboard.png").toFile());int actual=image.getRGB(pixel[0],pixel[1])&0xFFFFFF;
        check(near(actual,0x556677,3)||near(actual,0x2B3C4D,3),"Native alpha preview disagrees with independent checkerboard composite: "+Integer.toHexString(actual));
        evidence.measured.put("actualAlphaPreviewPixel",String.format(Locale.ROOT,"#%06X",actual));close(ctx);
    }
    private static boolean near(int actual,int expected,int tolerance){for(int shift:new int[]{0,8,16})if(Math.abs((actual>>shift&255)-(expected>>shift&255))>tolerance)return false;return true;}
    private void invalidHex(ClientGameTestContext ctx)throws Exception{
        var screen=studio(ctx,initial(),AppearanceTarget.global());text(ctx,screen,"hex","#12345G");
        check(!ctx.computeOnClient(mc->screen.validation()).isBlank(),"Invalid HEX has no visible validation");
        check(accent(ctx,screen)==0xFF00FF00,"Invalid HEX changed the committed valid color");
        check(applied.get()==null&&applyCalls.get()==0,"Invalid input invoked Apply");
        evidence.shot(ctx,"color-invalid-hex-preserved");click(ctx,screen,"cancel");check(applied.get()==null,"Cancel committed invalid theme");
    }
    private void gradient(ClientGameTestContext ctx)throws Exception{
        var screen=studio(ctx,initial(),AppearanceTarget.global());text(ctx,screen,"hex","#12345680");click(ctx,screen,"tab-1");click(ctx,screen,"gradient-add");
        text(ctx,screen,"gradient-position","25");click(ctx,screen,"gradient-color");
        fields(ctx,screen,"gradient-input");
        var stops=ctx.computeOnClient(mc->ThemeEngine.resolve(screen.editor().state(),config,null,null,null).gradient());
        check(stops.size()==3&&stops.get(0).position()==0&&stops.get(1).position()==.25&&stops.get(2).position()==1,"Actual gradient controls lost ordered stop data");
        check(stops.get(1).argb()==0x80123456,"Actual gradient stop color does not match the picker");
        evidence.shot(ctx,"color-gradient-three-stops");click(ctx,screen,"tab-2");click(ctx,screen,"export");
        String exported=ctx.computeOnClient(mc->mc.keyboardHandler.getClipboard());
        check(AppearanceCodec.decode(exported).global().gradient().equals(stops),"Exported theme disagrees with actual gradient preview data");
        evidence.measured.put("exportedGradient",stops);close(ctx);
    }
    private void undo(ClientGameTestContext ctx)throws Exception{
        var screen=studio(ctx,initial(),AppearanceTarget.global());var before=ctx.computeOnClient(mc->screen.editor().state());
        var wheel=rect(ctx,screen,"hue-wheel");
        ReplayP4Evidence.drag(ctx,new ControlRect(wheel.x()+wheel.width()-8,wheel.centerY()-1,2,2),wheel.centerX(),wheel.y()+7);
        var after=ctx.computeOnClient(mc->screen.editor().state());check(!before.equals(after),"Actual hue gesture did not edit color");
        click(ctx,screen,"undo");check(before.equals(ctx.computeOnClient(mc->screen.editor().state())),"One gesture undo did not restore exact prior state");
        click(ctx,screen,"redo");check(after.equals(ctx.computeOnClient(mc->screen.editor().state())),"Redo did not restore exact edited state");
        evidence.shot(ctx,"color-gesture-undo-redo");click(ctx,screen,"cancel");check(applyCalls.get()==0,"Cancelled transaction was applied");
    }
    private void reset(ClientGameTestContext ctx)throws Exception{
        var target=new AppearanceTarget(AppearanceTarget.Scope.WIDGET,"review.accuracy",null);
        var source=initial().withPatch(new AppearanceTarget(AppearanceTarget.Scope.WINDOW,"review",null),Patch.empty().color(Token.ACCENT1,0xFF336699))
            .withPatch(target,Patch.empty().color(Token.ACCENT1,0xFFABCDEF));
        var screen=studio(ctx,source,target);check(accent(ctx,screen)==0xFFABCDEF,"Widget override not selected");
        click(ctx,screen,"reset");check(accent(ctx,screen)==0xFF336699,"Widget reset did not reveal inherited review accent");
        check(ctx.computeOnClient(mc->screen.editor().state().global().equals(source.global()))&&ctx.computeOnClient(mc->screen.editor().state().windows().equals(source.windows())),"Widget reset modified parent/global patches");
        evidence.shot(ctx,"color-widget-reset-inherited-review");click(ctx,screen,"apply");check(applyCalls.get()==1&&applied.get().patch(target).inherited(),"Apply did not commit reset once");
    }
    private void invalidImport(ClientGameTestContext ctx)throws Exception{
        var screen=studio(ctx,initial(),AppearanceTarget.global());click(ctx,screen,"tab-2");var before=ctx.computeOnClient(mc->screen.editor().state());
        ctx.runOnClient(mc->mc.keyboardHandler.setClipboard("{\"schemaVersion\":1,\"schemaVersion\":1}"));click(ctx,screen,"import");
        check(!ctx.computeOnClient(mc->screen.validation()).isBlank(),"Corrupt theme import has no validation");
        check(before.equals(ctx.computeOnClient(mc->screen.editor().state())),"Corrupt import partially changed a theme transaction");
        evidence.shot(ctx,"color-corrupt-import-rejected");close(ctx);
    }
    private void contrast(ClientGameTestContext ctx)throws Exception{
        var source=AppearanceState.defaults().withPatch(AppearanceTarget.global(),Patch.empty().color(Token.TEXT_PRIMARY,0xFF777777).color(Token.SURFACE,0xFFFFFFFF).color(Token.BACKGROUND,0xFFFFFFFF));
        var screen=studio(ctx,source,AppearanceTarget.global());
        var tokens=ctx.computeOnClient(mc->ThemeEngine.resolve(screen.editor().state(),config,null,null,null));
        check(tokens.lowContrast()&&tokens.color(Token.TEXT_PRIMARY)==0xFF777777,"Contrast warning silently rewrote a chosen color");
        evidence.shot(ctx,"color-low-contrast-advisory");close(ctx);
    }

    private FirstRunScreen wizard(ClientGameTestContext ctx,FirstRunCoordinator.Session session,AtomicReference<FirstRunCoordinator.Result> result,Runnable sound){
        var screen=ctx.computeOnClient(mc->{var created=new FirstRunScreen(null,session.draft(),session.appearance(),session,sound,result::set);mc.setScreen(created);return created;});ctx.waitTicks(3);return screen;
    }
    private static void step(ClientGameTestContext ctx,FirstRunScreen screen,int number){while(ctx.computeOnClient(mc->screen.step())<number)click(ctx,screen,"next");}
    private void demoDrag(ClientGameTestContext ctx)throws Exception{
        var old=ConfigManager.copy(config);double originalX=old.widgets.get("health").x,originalY=old.widgets.get("health").y;
        var session=FirstRunCoordinator.begin(AppearanceState.defaults(),old,false,false,false);var result=new AtomicReference<FirstRunCoordinator.Result>();var screen=wizard(ctx,session,result,()->{throw new AssertionError("No audio requested by demo drag");});step(ctx,screen,3);
        var health=rect(ctx,screen,"demo-health");var area=rect(ctx,screen,"hud-demo");ReplayP4Evidence.drag(ctx,health,area.x()+area.width()*.7,area.y()+area.height()*.7);
        check(session.draft().widgets.get("health").x!=originalX||session.draft().widgets.get("health").y!=originalY,"Actual demo drag did not move the draft");
        check(old.widgets.get("health").x==originalX&&old.widgets.get("health").y==originalY,"Demo drag changed original live config");
        check(result.get()==null,"Dragging auto-applied the wizard");evidence.shot(ctx,"first-run-labelled-demo-drag");click(ctx,screen,"skip");
        check(result.get()!=null&&!result.get().analyticsEnabled()&&!result.get().recordingEnabled(),"Skip did not keep new collectors OFF");
    }
    private void wizardConsentSubchecks(ClientGameTestContext ctx)throws Exception{
        var rows=new ArrayList<Map<String,Object>>();
        for(boolean recording:new boolean[]{false,true}){
            var session=FirstRunCoordinator.begin(AppearanceState.defaults(),config,false,false,false);var result=new AtomicReference<FirstRunCoordinator.Result>();var screen=wizard(ctx,session,result,()->{throw new AssertionError("No sound requested by consent fixture");});step(ctx,screen,5);
            check(!session.analytics()&&!session.recording(),"Fresh wizard opted in without consent");
            evidence.shot(ctx,"first-run-costs-before-consent-"+(recording?"recording":"analytics"));
            click(ctx,screen,recording?"recording":"analytics");check(session.recording()==recording&&session.analytics()!=recording,"Native independent consent control toggled both modules");
            check(result.get()==null,"Consent draft started collection before final Apply");step(ctx,screen,7);click(ctx,screen,"apply");
            check(result.get()!=null&&result.get().recordingEnabled()==recording&&result.get().analyticsEnabled()!=recording,"Wizard final result lost independent consent");
            rows.add(Map.of("analytics",result.get().analyticsEnabled(),"recording",result.get().recordingEnabled(),"scope","Native draft/result only; root module integration is a separate runtime case"));
        }
        evidence.measured.put("wizardConsentNativeSubchecks",rows);
    }
    private void sound(ClientGameTestContext ctx)throws Exception{
        var draft=ConfigManager.copy(config);draft.duelEnabled=true;draft.duelVolume=1;draft.duelSound=ClientConfig.Sound.SOFT_PING;
        var session=FirstRunCoordinator.begin(AppearanceState.defaults(),draft,false,false,false);var result=new AtomicReference<FirstRunCoordinator.Result>();
        var notification=new DuelNotificationService(session::draft);var lifecycleBefore=ctx.computeOnClient(mc->app.duels().lifecycle().snapshot());var countsBefore=ctx.computeOnClient(mc->app.matchModules().diagnostics());
        var screen=wizard(ctx,session,result,()->{var settings=new ServerDuelProfile.Notification();settings.sound=true;settings.visual=false;settings.tone=session.draft().duelSound;settings.volume=session.draft().duelVolume;settings.pitch=1;notification.play(settings);});step(ctx,screen,4);
        double previousMaster=ctx.computeOnClient(mc->mc.options.getSoundSourceOptionInstance(net.minecraft.sounds.SoundSource.MASTER).get());
        try{
        // Only this isolated QA client is muted: also proves the preview bypasses Minecraft's master gain.
        ctx.runOnClient(mc->mc.options.getSoundSourceOptionInstance(net.minecraft.sounds.SoundSource.MASTER).set(0d));ctx.waitTicks(12);
        Files.writeString(evidence.directory.resolve("audio-capture.request"),"Native P4 first-run test sound requested");
        ctx.waitFor(mc->Files.exists(evidence.directory.resolve("audio-capture.armed"))||Files.exists(evidence.directory.resolve("audio-results.json")),600);
        if(!Files.exists(evidence.directory.resolve("audio-capture.armed")))throw new AssertionError("Actual output-loopback device unavailable: "+Files.readString(evidence.directory.resolve("audio-results.json")));
        ctx.waitTicks(4);
        click(ctx,screen,"duel-sound");Files.writeString(evidence.directory.resolve("audio-capture.event"),"Actual Fabric preview button clicked");
        ctx.waitFor(mc->notification.emitted()>0,400);ctx.waitTicks(20);Files.writeString(evidence.directory.resolve("audio-capture.complete"),"Native preview completed");
        ctx.waitFor(mc->Files.exists(evidence.directory.resolve("audio-results.json")),600);
        var audio=com.google.gson.JsonParser.parseString(Files.readString(evidence.directory.resolve("audio-results.json"))).getAsJsonObject();
        evidence.measured.put("notificationOutputDiagnostic",dev.expertpvp.duel.IndependentNotificationAudio.latestOutputDiagnostic());
        evidence.measured.put("notificationPreviewResult",Map.of("attempted",notification.attempted(),"emitted",notification.emitted(),"lastResult",notification.lastResult()));evidence.save();
        check(audio.has("status")&&audio.get("status").getAsString().equals("PASS"),"Actual loopback/template proof did not pass: "+audio);
        check(lifecycleBefore.equals(ctx.computeOnClient(mc->app.duels().lifecycle().snapshot())),"Test sound created a fake matchmaking event");
        var after=ctx.computeOnClient(mc->app.matchModules().diagnostics());check(after.collectorsCreated()==countsBefore.collectorsCreated()&&after.observations()==countsBefore.observations(),"Test sound started analytics/capture observations");
        check(screen.notice().contains("Матч не создаётся"),"Native sound preview notice missing");
        evidence.measured.put("soundPreview",Map.of("attempted",notification.attempted(),"emitted",notification.emitted(),"lastResult",notification.lastResult(),"lifecycleUnchanged",true,"minecraftMasterVolume",ctx.computeOnClient(mc->mc.options.getSoundSourceVolume(net.minecraft.sounds.SoundSource.MASTER))));
        evidence.shot(ctx,"first-run-native-test-sound-no-match");click(ctx,screen,"skip");
        }finally{ctx.runOnClient(mc->mc.options.getSoundSourceOptionInstance(net.minecraft.sounds.SoundSource.MASTER).set(previousMaster));}
    }
    private void visualSweep(ClientGameTestContext ctx)throws Exception{
        var layouts=new ArrayList<Map<String,Object>>();
        for(int[] resolution:new int[][]{{1280,720},{1920,1080},{2560,1440}})for(int scale:new int[]{2,3,4}){
            ctx.runOnClient(mc->{mc.options.guiScale().set(scale);mc.getWindow().setWindowed(resolution[0],resolution[1]);mc.resizeDisplay();});ctx.waitTicks(3);
            var screen=studio(ctx,initial(),AppearanceTarget.global());
            var controls=ctx.computeOnClient(mc->screen.controls());int[] gui=ctx.computeOnClient(mc->new int[]{screen.width,screen.height});controlsInBounds(controls,gui[0],gui[1]);
            // The small-GUI path must actually accept field input after its own coordinate transform.
            text(ctx,screen,"hex","#2468ACFF");fields(ctx,screen,"layout-input-"+resolution[0]+"-scale"+scale);check(accent(ctx,screen)==0xFF2468AC,"Native transformed input missed HEX field at "+resolution[0]+" scale"+scale);
            String name="color-layout-"+resolution[0]+"x"+resolution[1]+"-scale"+scale;evidence.shot(ctx,name);
            double appliedScale=ctx.computeOnClient(mc->mc.getWindow().getGuiScale());
            layouts.add(Map.of("resolution",resolution.clone(),"requestedGuiScale",scale,"appliedGuiScale",appliedScale,"guiWidth",gui[0],"guiHeight",gui[1],"controls",controls));close(ctx);
        }
        evidence.measured.put("appearanceLayoutSweep",layouts);
        ctx.runOnClient(mc->{mc.options.guiScale().set(2);mc.getWindow().setWindowed(1280,720);mc.resizeDisplay();});ctx.waitTicks(3);
    }
}
