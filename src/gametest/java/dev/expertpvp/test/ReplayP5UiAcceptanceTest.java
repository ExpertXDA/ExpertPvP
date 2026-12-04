package dev.expertpvp.test;

import dev.expertpvp.appearance.*;
import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.modules.*;
import dev.expertpvp.replay.storage.*;
import dev.expertpvp.replay.storage.library.StorageModel.*;
import dev.expertpvp.replay.storage.transport.*;
import dev.expertpvp.replay.storage.transport.TransportModel.*;
import dev.expertpvp.screens.*;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.components.*;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import static dev.expertpvp.test.ReplayP4Evidence.*;

/** UI-only supplement over a frozen earlier native capture; it never claims a fresh capture or complete arena. */
public final class ReplayP5UiAcceptanceTest implements FabricClientGameTest {
    private final ReplayP5Evidence evidence=new ReplayP5Evidence("replay-p5-ui");
    private ExpertPvPClient app;private Path externalSource,copy;private String sourceSha;private UUID originalRecording,seedView,seedRecording;
    private final Set<UUID> importedViews=new LinkedHashSet<>(),importedRecordings=new LinkedHashSet<>();
    private record Source(UUID view,UUID recording,String sha256){}
    @Override public void runTest(ClientGameTestContext ctx){
        if(!Boolean.getBoolean("expertpvp.replayP5Ui"))return;
        app=ExpertPvPClient.instance();
        try{
            evidence.report.put("scope","Actual native library/settings/details/transfer controls and Fabric text/mouse input. Setup imports a copied, frozen earlier native EPRJ through the public backend; NOT a new capture, floor-completeness or complete P5 proof. Assigned supplemental portions RET05/RET09/SAFE07 only; no Computer Use.");
            ctx.runOnClient(mc->{mc.options.guiScale().set(2);mc.getWindow().setWindowed(1440,900);mc.options.pauseOnLostFocus=false;mc.resizeDisplay();mc.setScreen(null);});
            prepare(ctx);
            evidence.run("RET-05",()->retention(ctx));
            evidence.run("RET-09",()->exportsAndImports(ctx));
            evidence.run("SAFE-07",()->{
                check(importedViews.size()==2&&importedRecordings.size()==2,"Both actual transfer forms did not complete separate imports");
                check(sha(externalSource).equals(sourceSha)&&sha(copy).equals(sourceSha),"UI transfer changed either frozen input or owned input copy");
                try(var read=new EprjJournalReader(externalSource,EprjLimits.DEFAULT)){check(read.status()==EprjJournalReader.Status.READY&&read.header().recordingId().equals(originalRecording),"Frozen source identity/status changed");}
                evidence.measured.put("explicitUiConsent",Map.of("normalAndPrivateConfirmationClicks",2,"normalConfirmationCancel",1,"pathEntryCount",4,"importInspectThenCommitCount",2,"sourceUnchanged",true,"importedSavedViews",List.copyOf(importedViews),"scope","Actual controls; privacy semantics/full canary coverage remain in distinct privacy actor"));
            });
        }catch(Throwable failure){evidence.report.put("fatal",failure.toString());var trace=new StringWriter();failure.printStackTrace(new PrintWriter(trace));evidence.report.put("fatalStack",trace.toString());}
        finally{try{ctx.runOnClient(mc->{if(mc.screen instanceof ReplayTransferScreen transfer)transfer.onClose();app.replayUi().currentReview().ifPresent(CombatReviewScreen::dismiss);mc.setScreen(null);});idle(ctx);}catch(Throwable failure){evidence.report.put("cleanupFailure",failure.toString());evidence.report.put("fatal","UI actor cleanup failed");}evidence.finish();}
        check(!"FAIL".equals(evidence.report.get("status")),"P5 actual UI actor failed: "+evidence.directory.resolve("results.json"));
    }
    private void prepare(ClientGameTestContext ctx)throws Exception{
        String selected=System.getProperty("expertpvp.p5UiSource");check(selected!=null&&!selected.isBlank(),"Root must provide frozen actual native EPRJ via expertpvp.p5UiSource");
        externalSource=Path.of(selected).toAbsolutePath().normalize();check(Files.isRegularFile(externalSource,LinkOption.NOFOLLOW_LINKS)&&!Files.isSymbolicLink(externalSource),"Frozen native source is not a regular file");sourceSha=sha(externalSource);
        try(var reader=new EprjJournalReader(externalSource,EprjLimits.DEFAULT)){check(reader.status()==EprjJournalReader.Status.READY,"Frozen native source not semantically READY");originalRecording=reader.header().recordingId();}
        Files.createDirectories(evidence.directory.resolve("inputs"));copy=evidence.directory.resolve("inputs/frozen-native.eprj").toAbsolutePath();Files.copy(externalSource,copy);check(sourceSha.equals(sha(copy)),"Owned native fixture copy changed");
        var preview=await(ctx,app.replayTransfers().inspectImport(copy,Cancellation.NONE));var imported=await(ctx,app.replayTransfers().importAndSave(copy,preview.snapshotSha256(),Cancellation.NONE));check(imported.status()==ReplayTransferService.Status.IMPORTED_SAVED,"Public backend setup import failed: "+imported);seedView=imported.viewId();
        try(var view=await(ctx,app.replayStorage().getView(seedView))){check(view.value().saved()&&view.value().recordings().size()==1,"Setup import not a distinct SAVED single recording");seedRecording=view.value().recordings().getFirst();check(!seedRecording.equals(originalRecording),"Setup import reused original source UUID");}
        evidence.measured.put("fixture",Map.of("provenance","Copied root-selected frozen actual native capture from earlier P5 run; not newly captured by this actor","externalSource",externalSource.toString(),"bytes",Files.size(copy),"sha256",sourceSha,"originalRecording",originalRecording,"seedView",seedView,"seedRecording",seedRecording,"setupImport",imported));
        library(ctx);evidence.shot(ctx,"library-seeded-native-source");
    }
    private void library(ClientGameTestContext ctx){ctx.runOnClient(mc->app.openReplayLibrary(null));ctx.waitFor(mc->mc.screen instanceof ReplayLibraryScreen&&app.replayUi().entries().stream().anyMatch(entry->entry.matchId().equals(seedView)),800);}
    private void retention(ClientGameTestContext ctx)throws Exception{
        check(ctx.computeOnClient(mc->app.moduleSettings().get().retention)==ModuleSettings.Retention.DELETE_AFTER_REVIEW,"Fresh UI gameDir must start with default DELETE_AFTER_REVIEW");
        Path preferences=app.moduleSettings().file();String before=Files.exists(preferences)?sha(preferences):"ABSENT";
        clickButton(ctx,"Хранение");ctx.waitFor(mc->mc.screen instanceof ReplayStorageSettingsScreen,100);clickButton(ctx,"Временные записи: удалять после обзора");
        check(buttonEnabled(ctx,"Временные записи: хранить с ограничениями"),"KEEP draft selection did not reach actual control");check(activeSliders(ctx)==4,"KEEP draft did not enable all three retention controls");evidence.shot(ctx,"keep-temp-draft-before-cancel");clickButton(ctx,"Отмена");ctx.waitFor(mc->mc.screen instanceof ReplayLibraryScreen,100);
        check(ctx.computeOnClient(mc->app.moduleSettings().get().retention)==ModuleSettings.Retention.DELETE_AFTER_REVIEW,"Cancel committed the retention draft");check(before.equals(Files.exists(preferences)?sha(preferences):"ABSENT"),"Cancel changed persisted module bytes");
        clickButton(ctx,"Хранение");ctx.waitFor(mc->mc.screen instanceof ReplayStorageSettingsScreen,100);clickButton(ctx,"Временные записи: удалять после обзора");clickButton(ctx,"Применить");ctx.waitFor(mc->mc.screen instanceof ReplayLibraryScreen&&app.moduleSettings().get().retention==ModuleSettings.Retention.KEEP_TEMP,500);
        check(Files.isRegularFile(preferences),"Apply did not persist module settings");String applied=sha(preferences);var errors=new ArrayList<String>();
        try(var persisted=new ModuleSettingsManager(preferences.getParent(),errors::add)){var value=persisted.get();check(errors.isEmpty()&&value.retention==ModuleSettings.Retention.KEEP_TEMP,"Independent reopen did not read applied KEEP preference");check(value.keepTempDays==7&&value.keepTempCount==20&&value.keepTempBytes==2L*1024*1024*1024,"KEEP default joint policy differs from literal7d/20/2GiB");}
        clickButton(ctx,"Хранение");ctx.waitFor(mc->mc.screen instanceof ReplayStorageSettingsScreen,100);check(buttonEnabled(ctx,"Временные записи: хранить с ограничениями")&&activeSliders(ctx)==4,"Reopened native settings lost persisted KEEP selection");evidence.shot(ctx,"keep-temp-applied-reopened");clickButton(ctx,"Отмена");
        check(applied.equals(sha(preferences)),"Reopened Cancel changed applied bytes");evidence.measured.put("keepUi",Map.of("beforeSha256",before,"appliedSha256",applied,"cancelUnchanged",true,"applyPersisted",true,"reopenFromDisk",true,"days",7,"count",20,"bytes",2L*1024*1024*1024));
    }
    private void exportsAndImports(ClientGameTestContext ctx)throws Exception{
        Files.createDirectories(evidence.directory.resolve("exports"));
        for(Privacy privacy:Privacy.values()){
            library(ctx);click(ctx,ctx.computeOnClient(mc->((ReplayLibraryScreen)mc.screen).controls().get("match-"+seedView)));ctx.waitFor(mc->mc.screen instanceof ReplayRecordScreen,600);evidence.shot(ctx,"details-"+privacy.name().toLowerCase(Locale.ROOT));clickButton(ctx,"Экспорт");ctx.waitFor(mc->mc.screen instanceof ReplayTransferScreen,200);ctx.waitFor(mc->enabled(mc.screen,"Экспортировать"),800);
            check(textFields(ctx)==1&&buttonCount(ctx)==3,"Export native control count changed");Path destination=evidence.directory.resolve("exports/ui-"+privacy.name().toLowerCase(Locale.ROOT)+".eprb").toAbsolutePath();typePath(ctx,destination);
            if(privacy==Privacy.HIDE_NAMES_HOST_TEXT){clickButton(ctx,"Скрыть имена, сервер и текст: НЕТ");check(buttonEnabled(ctx,"Скрыть имена, сервер и текст: ДА"),"Private selector did not toggle");check(pathValue(ctx).equals(destination.toString()),"Privacy toggle lost typed destination");}
            clickButton(ctx,"Экспортировать");ctx.waitFor(mc->mc.screen instanceof GlassConfirmScreen,100);check(buttonCount(ctx)==2&&!Files.exists(destination),"Export wrote before explicit confirmation");evidence.shot(ctx,"confirm-export-"+privacy.name().toLowerCase(Locale.ROOT));
            if(privacy==Privacy.ORIGINAL){clickTranslated(ctx,"expertpvp.cancel");ctx.waitFor(mc->mc.screen instanceof ReplayTransferScreen,100);check(!Files.exists(destination),"Cancel created export bytes");check(pathValue(ctx).equals(destination.toString()),"Cancel lost typed path");clickButton(ctx,"Экспортировать");ctx.waitFor(mc->mc.screen instanceof GlassConfirmScreen,100);}
            clickTranslated(ctx,"expertpvp.confirm");ctx.waitFor(mc->mc.screen instanceof ReplayTransferScreen&&enabled(mc.screen,"Экспортировать")&&app.replayStorage().diagnostics().active()==0&&app.replayStorage().diagnostics().queued()==0,1000);check(Files.isRegularFile(destination),"Confirmed UI export did not publish output");String outputSha=sha(destination);
            try(var inspected=new ReplayTransport(TransportLimits.DEFAULT,new ByteBudget(EprjLimits.DEFAULT.managedBytes())).inspect(destination,Cancellation.NONE)){check(inspected.grouping().privacy()==privacy,"Actual UI privacy mode differs from bundle");check(inspected.entries().stream().filter(entry->entry.kind()==Kind.JOURNAL).count()==1&&inspected.entries().stream().noneMatch(entry->entry.kind()==Kind.RAW_SUMMARY||entry.kind()==Kind.RAW_NOTES),"Single-journal source unexpectedly gained companions");}
            evidence.shot(ctx,"export-completed-"+privacy.name().toLowerCase(Locale.ROOT));clickButton(ctx,"Назад");ctx.waitFor(mc->mc.screen instanceof ReplayRecordScreen,100);clickButton(ctx,"Закрыть");ctx.waitFor(mc->mc.screen instanceof ReplayLibraryScreen,100);
            clickButton(ctx,"Импорт");ctx.waitFor(mc->mc.screen instanceof ReplayTransferScreen,100);check(textFields(ctx)==1&&buttonCount(ctx)==3&&!buttonEnabled(ctx,"Импортировать и сохранить"),"Import controls allow commit before inspection");typePath(ctx,destination);check(!buttonEnabled(ctx,"Импортировать и сохранить"),"Typing alone bypassed inspect");clickButton(ctx,"Проверить файл EPRJ / EPRB");ctx.waitFor(mc->enabled(mc.screen,"Импортировать и сохранить"),800);evidence.shot(ctx,"import-inspected-"+privacy.name().toLowerCase(Locale.ROOT));
            var before=ctx.computeOnClient(mc->app.replayUi().entries().stream().map(entry->entry.matchId()).collect(java.util.stream.Collectors.toSet()));clickButton(ctx,"Импортировать и сохранить");ctx.waitFor(mc->app.replayUi().entries().stream().anyMatch(entry->!before.contains(entry.matchId())&&entry.saved()),1000);
            UUID newView=ctx.computeOnClient(mc->app.replayUi().entries().stream().filter(entry->!before.contains(entry.matchId())&&entry.saved()).map(entry->entry.matchId()).findFirst().orElseThrow());Source verified=verifyImported(ctx,newView,privacy);check(importedViews.add(newView)&&importedRecordings.add(verified.recording()),"Repeated import reused local identity");check(!verified.recording().equals(seedRecording)&&!verified.recording().equals(originalRecording),"UI import reused source recording UUID");check(outputSha.equals(sha(destination)),"UI import changed selected EPRB bytes");evidence.shot(ctx,"import-saved-"+privacy.name().toLowerCase(Locale.ROOT));evidence.measured.put("actual-ui-"+privacy,Map.of("file",destination.toString(),"bytes",Files.size(destination),"sha256",outputSha,"privacy",privacy,"imported",verified,"pathFieldUsed",true,"inspectButtonUsed",true,"commitButtonUsed",true));clickButton(ctx,"Назад");
        }
        idle(ctx);
    }
    private Source verifyImported(ClientGameTestContext ctx,UUID viewId,Privacy privacy)throws Exception{
        UUID recording;try(var view=await(ctx,app.replayStorage().getView(viewId))){check(view.value().saved()&&view.value().importNamespace().equals(viewId)&&view.value().recordings().size()==1,"UI import not isolated SAVED");recording=view.value().recordings().getFirst();}
        final UUID id=recording;return await(ctx,app.replayStorage().executeBulk(context->{var permit=context.acquireRead(id);try(var reader=new EprjJournalReader(permit.path(),EprjLimits.DEFAULT,context.budget(),(confirmed,failure)->{if(!confirmed)permit.retainCloseUncertain("P5 UI verification reader close failed: "+failure);})){if(reader.status()!=EprjJournalReader.Status.READY||!reader.header().recordingId().equals(id))throw new IOException("UI imported journal failed managed identity/READY");if(privacy==Privacy.HIDE_NAMES_HOST_TEXT){var first=reader.readFrame(0);if(!(first.payload() instanceof dev.expertpvp.replay.model.EprjModel.Meta meta))throw new IOException("Private META absent");var json=com.google.gson.JsonParser.parseString(meta.json()).getAsJsonObject();if(json.has("host")||json.has("serverProfileId")||!json.getAsJsonObject("privacyFlags").get("anonymized").getAsBoolean())throw new IOException("UI private export did not hide native META");}return new Source(viewId,id,permit.expectedIdentity().sha256());}}));
    }
    private static int textFields(ClientGameTestContext ctx){return ctx.computeOnClient(mc->(int)mc.screen.children().stream().filter(value->value instanceof EditBox).count());}
    private static int buttonCount(ClientGameTestContext ctx){return ctx.computeOnClient(mc->(int)mc.screen.children().stream().filter(value->value instanceof Button).count());}
    private static int activeSliders(ClientGameTestContext ctx){return ctx.computeOnClient(mc->(int)mc.screen.children().stream().filter(value->value instanceof AbstractSliderButton slider&&slider.active).count());}
    private static boolean enabled(Screen screen,String label){return screen.children().stream().anyMatch(value->value instanceof AbstractWidget widget&&widget.active&&widget.visible&&widget.getMessage().getString().equals(label));}
    private static boolean buttonEnabled(ClientGameTestContext ctx,String label){return ctx.computeOnClient(mc->enabled(mc.screen,label));}
    private static void clickTranslated(ClientGameTestContext ctx,String key){clickButton(ctx,ctx.computeOnClient(mc->Component.translatable(key).getString()));}
    private static void clickButton(ClientGameTestContext ctx,String label){click(ctx,ctx.computeOnClient(mc->{var widget=mc.screen.children().stream().filter(value->value instanceof AbstractWidget w&&w.active&&w.visible&&w.getMessage().getString().equals(label)).map(value->(AbstractWidget)value).findFirst().orElseThrow(()->new AssertionError("Actual UI button absent: "+label));return actual(mc.screen,new ControlRect(widget.getX(),widget.getY(),widget.getWidth(),widget.getHeight()));}));}
    private static ControlRect actual(Screen screen,ControlRect rect){ReplayScreenLayout.Kind kind=screen instanceof ReplayTransferScreen?ReplayScreenLayout.Kind.TRANSFER:screen instanceof ReplayStorageSettingsScreen?ReplayScreenLayout.Kind.SETTINGS:screen instanceof ReplayRecordScreen?ReplayScreenLayout.Kind.RECORD:null;return kind==null?rect:ReplayScreenLayout.fit(kind,screen.width,screen.height).actual(rect);}
    private static void typePath(ClientGameTestContext ctx,Path path){var rect=ctx.computeOnClient(mc->{var field=mc.screen.children().stream().filter(value->value instanceof EditBox).map(value->(EditBox)value).findFirst().orElseThrow();return actual(mc.screen,new ControlRect(field.getX(),field.getY(),field.getWidth(),field.getHeight()));});replaceText(ctx,rect,path.toString());check(pathValue(ctx).equals(path.toString()),"Actual path field text differs from native typed input");}
    private static String pathValue(ClientGameTestContext ctx){return ctx.computeOnClient(mc->mc.screen.children().stream().filter(value->value instanceof EditBox).map(value->((EditBox)value).getValue()).findFirst().orElseThrow());}
    private void idle(ClientGameTestContext ctx){ctx.waitFor(mc->{var storage=app.replayStorage().diagnostics();return storage.active()==0&&storage.queued()==0&&storage.retirements()==0;},800);}
    private static <T>T await(ClientGameTestContext ctx,CompletableFuture<T> future)throws Exception{ctx.waitFor(mc->future.isDone(),1000);return future.get(1,TimeUnit.SECONDS);}
    private static String sha(Path path)throws Exception{try(var input=Files.newInputStream(path)){var digest=MessageDigest.getInstance("SHA-256");byte[] bytes=new byte[65536];for(int read;(read=input.read(bytes))>=0;)if(read>0)digest.update(bytes,0,read);return HexFormat.of().formatHex(digest.digest());}}
}
