package dev.expertpvp.screens;

import dev.expertpvp.i18n.UiText;
import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.appearance.*;
import static dev.expertpvp.appearance.AppearanceState.Token.*;
import dev.expertpvp.replay.storage.transport.*;
import dev.expertpvp.replay.storage.transport.TransportModel.Privacy;
import dev.expertpvp.visual.*;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Explicit local file selection/preview. No native dialog blocks the live client. */
public final class ReplayTransferScreen extends Screen {
    public enum Mode {IMPORT,EXPORT}
    private final Screen parent;private final ExpertPvPClient app;private final Mode mode;private final UUID view;
    private final AtomicBoolean cancelled=new AtomicBoolean();
    private GlassTextField path;private GlassButton commit;private String typed="",notice="",inspectedPath="";
    private boolean hideNames,started,closed,privacyOptions;
    private UiViewport canvas;
    private CompletableFuture<ReplayTransferService.ImportPreview> inspection;
    private CompletableFuture<ReplayTransferService.ExportPreview> preview;
    private CompletableFuture<ReplayTransferService.Result> operation;
    private ReplayTransferService.ImportPreview imported;private ReplayTransferService.ExportPreview exported;
    public ReplayTransferScreen(Screen parent,ExpertPvPClient app,Mode mode,UUID view){
        super(Component.literal(mode==Mode.IMPORT?UiText.tr("expertpvp.ui.import_recording_26c8af17"):UiText.tr("expertpvp.ui.export_recording_3dff8388")));this.parent=parent;this.app=app;this.mode=mode;this.view=view;
        privacyOptions=app.moduleSettings().get().offerAnonymization;
        if(mode==Mode.EXPORT)typed=net.minecraft.client.Minecraft.getInstance().gameDirectory.toPath().resolve("expertpvp/exports").resolve(view+"-"+System.currentTimeMillis()+".eprb").toString();
        app.replayUi().registerTransferCancellation(cancelled);
    }
    private GlassButton button(int x,int y,int w,String text,Runnable action){var button=new GlassButton(x,y,w,24,Component.literal(text),action,()->app.config().get());addRenderableWidget(button);return button;}
    @Override protected void init(){
        if(path!=null)typed=path.getValue();clearWidgets();canvas=ReplayScreenLayout.fit(ReplayScreenLayout.Kind.TRANSFER,width,height);int width=canvas.canvasWidth(),height=canvas.canvasHeight();int w=Math.min(width-24,520),x=(width-w)/2,y=Math.max(38,height/2-96);
        path=new GlassTextField(font,x,y+28,w,Component.literal(UiText.tr("expertpvp.ui.local_file_path_257f9141")),()->app.config().get());path.setMaxLength(4096);path.setValue(typed);addRenderableWidget(path);
        if(mode==Mode.IMPORT)button(x,y+66,w,UiText.tr("expertpvp.ui.verify_eprj_eprb_file_1c0d5d96"),this::inspect);
        else if(!privacyOptions)button(x,y+66,w,UiText.tr("expertpvp.ui.privacy_options_8e7390ec"),()->{privacyOptions=true;init();});
        else button(x,y+66,w,UiText.tr("expertpvp.ui.hide_names_server_and_text_27325abc")+(hideNames?UiText.tr("expertpvp.ui.yes_6e782106"):UiText.tr("expertpvp.ui.no_73766e68")),()->{if(exported!=null&&!exported.privacySupported()){notice=ReplayTransferText.privacyUnavailable();return;}hideNames=!hideNames;init();});
        commit=button(x,height-68,w,mode==Mode.IMPORT?UiText.tr("expertpvp.ui.import_and_save_a23a886f"):UiText.tr("expertpvp.ui.export_78dfcef1"),this::confirm);
        button(x,height-36,w,UiText.tr("expertpvp.ui.back_1a9fb1f3"),this::onClose);
        if(!started){started=true;if(mode==Mode.EXPORT)loadExport();}
    }
    private boolean busy(){return operation!=null||inspection!=null||preview!=null;}
    private Path selected(){String value=path.getValue().strip();if(value.isEmpty())throw new IllegalArgumentException(UiText.tr("expertpvp.ui.enter_a_local_file_path_5bac5e2d"));return Path.of(value).toAbsolutePath().normalize();}
    private void inspect(){if(busy())return;try{Path selected=selected();inspectedPath=selected.toString();imported=null;inspection=app.replayTransfers().inspectImport(selected,cancelled::get);notice=UiText.tr("expertpvp.ui.verifying_contents_and_checksums_4de00757");}catch(RuntimeException failure){notice=message(failure);}}
    private void loadExport(){preview=app.replayTransfers().previewExport(view,cancelled::get);notice=UiText.tr("expertpvp.ui.checking_recording_contents_f46efcd3");}
    private void confirm(){
        if(busy()||closed)return;
        try{
            Path selected=selected();
            if(mode==Mode.IMPORT){if(imported==null||!selected.toString().equals(inspectedPath)){notice=UiText.tr("expertpvp.ui.verify_the_selected_file_first_64f0ce89");return;}operation=app.replayTransfers().importAndSave(selected,imported.snapshotSha256(),cancelled::get);}
            else{
                if(exported==null){loadExport();return;}if(hideNames&&!exported.privacySupported()){notice=ReplayTransferText.privacyUnavailable();return;}
                Runnable write=()->{operation=app.replayTransfers().export(view,exported.revision(),selected,hideNames?Privacy.HIDE_NAMES_HOST_TEXT:Privacy.ORIGINAL,cancelled::get);notice=UiText.tr("expertpvp.ui.creating_a_separate_verified_copy_c21ab0b5");};
                if(app.moduleSettings().get().askBeforeExport)minecraft.setScreen(new GlassConfirmScreen(this,Component.literal(hideNames?UiText.tr("expertpvp.ui.export_a_copy_without_names_server_details_and_text__d6875627"):UiText.tr("expertpvp.ui.export_the_recording_with_names_server_details_and_n_b78a42a4")),write,()->app.config().get()));else write.run();
            }
        }catch(RuntimeException failure){notice=message(failure);}
    }
    @Override public void tick(){
        if(closed)return;
        if(inspection!=null&&inspection.isDone()){var done=inspection;inspection=null;try{imported=done.join();notice=UiText.tr("expertpvp.ui.verified_recordings_6cbaaa01")+imported.journals()+UiText.tr("expertpvp.ui.summaries_dab5d3e6")+imported.summaries()+UiText.tr("expertpvp.ui.notes_db54af23")+imported.notes()+(imported.recovered()?UiText.tr("expertpvp.ui.partial_recording_b6cd6b61"):"");}catch(CompletionException failure){notice=UiText.tr("expertpvp.ui.import_not_confirmed_696aadc1")+message(failure);}}
        if(preview!=null&&preview.isDone()){var done=preview;preview=null;try{exported=done.join();notice=UiText.tr("expertpvp.ui.copy_contains_recordings_efa00b70")+exported.journals()+UiText.tr("expertpvp.ui.summaries_dab5d3e6")+exported.summaries()+UiText.tr("expertpvp.ui.notes_db54af23")+exported.notes();}catch(CompletionException failure){notice=UiText.tr("expertpvp.ui.export_unavailable_912d6373")+message(failure);}}
        if(operation!=null&&operation.isDone()){var done=operation;operation=null;try{var result=done.join();notice=ReplayTransferText.result(result.status());if(result.status()==ReplayTransferService.Status.IMPORTED_SAVED)app.replayUi().refreshLibrary();}catch(CompletionException failure){notice=message(failure);}}
        commit.active=!busy()&&(mode==Mode.EXPORT?exported!=null:imported!=null&&path.getValue().strip().equals(inspectedPath));
    }
    private static String message(Throwable failure){ExpertPvPClient.LOGGER.warn("Replay transfer UI: {}",failure.toString());return ReplayTransferText.error(failure);}
    @Override public void render(GuiGraphics gui,int mx,int my,float delta){try(var scope=ThemeManager.scope(app.config().get(),"library",null)){
        gui.fill(0,0,width,height,ThemeManager.color(BACKGROUND,0xFF080E19));gui.pose().pushMatrix();try{gui.pose().translate((float)canvas.offsetX(),(float)canvas.offsetY());gui.pose().scale((float)canvas.scale(),(float)canvas.scale());int width=canvas.canvasWidth(),height=canvas.canvasHeight();gui.drawCenteredString(font,title,width/2,16,ThemeManager.textColor(0xFFF0F1FA));int w=Math.min(width-24,520),x=(width-w)/2,y=Math.max(38,height/2-96);
        gui.drawWordWrap(font,Component.literal(mode==Mode.IMPORT?UiText.tr("expertpvp.ui.the_original_file_stays_unchanged_a85b8ee0"):UiText.tr("expertpvp.ui.creates_a_new_file_existing_files_are_not_replaced_37cbd0d2")),x,y+4,w,ThemeManager.color(TEXT_SECONDARY,0xFFB8C9DA));
        if(mode==Mode.EXPORT){gui.drawWordWrap(font,Component.literal(hideNames?UiText.tr("expertpvp.ui.names_server_details_and_free_text_are_hidden_uuids__a6ae8339"):UiText.tr("expertpvp.ui.the_copy_may_contain_names_server_details_and_notes__e39c68a0")),x,y+98,w,ThemeManager.color(TEXT_SECONDARY,0xFFB8C9DA));}
        gui.drawWordWrap(font,Component.literal(notice),x,height-106,w,ThemeManager.color(WARN,0xFFFFCD75));super.render(gui,(int)canvas.logicalX(mx),(int)canvas.logicalY(my),delta);}finally{gui.pose().popMatrix();}
    }}
    private MouseButtonEvent logical(MouseButtonEvent event){return new MouseButtonEvent(canvas.logicalX(event.x()),canvas.logicalY(event.y()),event.buttonInfo());}
    @Override public boolean mouseClicked(MouseButtonEvent event,boolean twice){return super.mouseClicked(logical(event),twice);}
    @Override public boolean mouseReleased(MouseButtonEvent event){return super.mouseReleased(logical(event));}
    @Override public boolean mouseDragged(MouseButtonEvent event,double dx,double dy){return super.mouseDragged(logical(event),dx/canvas.scale(),dy/canvas.scale());}
    @Override public void mouseMoved(double x,double y){super.mouseMoved(canvas.logicalX(x),canvas.logicalY(y));}
    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical){return super.mouseScrolled(canvas.logicalX(x),canvas.logicalY(y),horizontal,vertical);}
    @Override public void onClose(){if(closed)return;closed=true;cancelled.set(true);app.replayUi().unregisterTransferCancellation(cancelled);minecraft.setScreen(parent instanceof CombatReviewScreen review&&review.closed()?null:parent);}
    @Override public boolean isPauseScreen(){return false;}
}
