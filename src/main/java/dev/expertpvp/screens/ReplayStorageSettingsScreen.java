package dev.expertpvp.screens;

import dev.expertpvp.i18n.UiText;
import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.appearance.*;
import static dev.expertpvp.appearance.AppearanceState.Token.*;
import dev.expertpvp.modules.*;
import dev.expertpvp.visual.*;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import java.util.concurrent.*;

/** Retention settings are independent of recording/analytics consent. Drafts do not start storage work. */
public final class ReplayStorageSettingsScreen extends Screen {
    private final Screen parent;private final ExpertPvPClient app;private final ModuleSettings draft;
    private UiViewport canvas;private CompletableFuture<Void> saving;private String notice="";
    public ReplayStorageSettingsScreen(Screen parent,ExpertPvPClient app){super(Component.literal(UiText.tr("expertpvp.ui.recording_storage_4a48cc76")));this.parent=parent;this.app=app;draft=ModuleSettingsManager.copy(app.moduleSettings().get());}
    private void button(int x,int y,int w,String text,Runnable action){addRenderableWidget(new GlassButton(x,y,w,24,Component.literal(text),action,()->app.config().get()));}
    private void slider(int y,String label,double value,double min,double max,double step,java.util.function.DoubleConsumer consumer,boolean active){
        var slider=new GlassSlider(16,y,canvas.canvasWidth()-32,label,value,min,max,step,consumer,()->app.config().get());slider.active=active;addRenderableWidget(slider);
    }
    @Override protected void init(){
        clearWidgets();canvas=ReplayScreenLayout.fit(ReplayScreenLayout.Kind.SETTINGS,width,height);int w=canvas.canvasWidth(),h=canvas.canvasHeight();
        button(16,44,w-32,UiText.tr("expertpvp.ui.temporary_recordings_40273b94")+(draft.retention==ModuleSettings.Retention.DELETE_AFTER_REVIEW?UiText.tr("expertpvp.ui.delete_after_review_85b9f4d1"):UiText.tr("expertpvp.ui.keep_within_limits_024f0107")),()->{draft.retention=draft.retention==ModuleSettings.Retention.DELETE_AFTER_REVIEW?ModuleSettings.Retention.KEEP_TEMP:ModuleSettings.Retention.DELETE_AFTER_REVIEW;init();});
        boolean keep=draft.retention==ModuleSettings.Retention.KEEP_TEMP;
        slider(76,UiText.tr("expertpvp.ui.keep_for_days_c8e80a24"),draft.keepTempDays,1,365,1,value->draft.keepTempDays=(int)value,keep);
        slider(112,UiText.tr("expertpvp.ui.temporary_matches_444a469a"),draft.keepTempCount,1,200,1,value->draft.keepTempCount=(int)value,keep);
        slider(148,UiText.tr("expertpvp.ui.all_temporary_recordings_mib_81ef88fc"),draft.keepTempBytes/1048576d,1,2048,1,value->draft.keepTempBytes=(long)value*1048576,keep);
        slider(184,UiText.tr("expertpvp.ui.single_match_limit_mib_f0ed22f2"),draft.matchQuotaBytes/1048576d,1,2048,1,value->draft.matchQuotaBytes=(long)value*1048576,true);
        int confirmWidth=(w-38)/2;
        button(16,224,confirmWidth,UiText.tr("expertpvp.ui.confirm_saving_5699a4a8")+(draft.askBeforeSave?UiText.tr("expertpvp.ui.yes_6e782106"):UiText.tr("expertpvp.ui.no_73766e68")),()->{draft.askBeforeSave=!draft.askBeforeSave;init();});
        button(22+confirmWidth,224,confirmWidth,UiText.tr("expertpvp.ui.confirm_export_e39eae00")+(draft.askBeforeExport?UiText.tr("expertpvp.ui.yes_6e782106"):UiText.tr("expertpvp.ui.no_73766e68")),()->{draft.askBeforeExport=!draft.askBeforeExport;init();});
        button(16,254,w-32,UiText.tr("expertpvp.ui.offer_name_redaction_5f6e9508")+(draft.offerAnonymization?UiText.tr("expertpvp.ui.yes_6e782106"):UiText.tr("expertpvp.ui.no_73766e68")),()->{draft.offerAnonymization=!draft.offerAnonymization;init();});
        button(16,h-34,(w-38)/2,UiText.tr("expertpvp.ui.cancel_8fbe9b75"),this::onClose);button(22+(w-38)/2,h-34,(w-38)/2,UiText.tr("expertpvp.ui.apply_e15f960d"),()->{
            if(saving!=null)return;try{draft.validate();saving=app.applyModuleSettingsAsync(draft);notice=UiText.tr("expertpvp.ui.saving_settings_210c9ebf");}catch(RuntimeException failure){ExpertPvPClient.LOGGER.warn("Storage preferences rejected: {}",failure.toString());notice=UiText.tr("expertpvp.ui.could_not_apply_settings_check_the_storage_limits_3afdf15c");}
        });
    }
    @Override public void tick(){if(saving!=null&&saving.isDone()){var done=saving;saving=null;try{done.join();minecraft.setScreen(parent);}catch(CompletionException failure){notice=UiText.tr("expertpvp.ui.could_not_confirm_saving_settings_f8114ab4");}}}
    @Override public void render(GuiGraphics gui,int mx,int my,float delta){try(var scope=ThemeManager.scope(app.config().get(),"library",null)){
        gui.fill(0,0,width,height,ThemeManager.color(BACKGROUND,0xFF080E19));gui.pose().pushMatrix();try{gui.pose().translate((float)canvas.offsetX(),(float)canvas.offsetY());gui.pose().scale((float)canvas.scale(),(float)canvas.scale());
        int w=canvas.canvasWidth(),h=canvas.canvasHeight();gui.drawCenteredString(font,title,w/2,14,ThemeManager.textColor(0xFFF0F1FA));
        String detail=notice.isBlank()?(draft.retention==ModuleSettings.Retention.DELETE_AFTER_REVIEW?UiText.tr("expertpvp.ui.deletion_waits_for_the_player_to_close_saved_recordi_0b71046e"):UiText.tr("expertpvp.ui.age_match_count_and_total_size_limits_apply_together_5ce7a31a")):notice;
        gui.drawString(font,font.plainSubstrByWidth(detail,w-32),16,h-52,ThemeManager.color(notice.isBlank()?TEXT_SECONDARY:WARN,0xFFB8C9DA),false);super.render(gui,(int)canvas.logicalX(mx),(int)canvas.logicalY(my),delta);}finally{gui.pose().popMatrix();}
    }}
    private MouseButtonEvent logical(MouseButtonEvent event){return new MouseButtonEvent(canvas.logicalX(event.x()),canvas.logicalY(event.y()),event.buttonInfo());}
    @Override public boolean mouseClicked(MouseButtonEvent event,boolean twice){return super.mouseClicked(logical(event),twice);}
    @Override public boolean mouseReleased(MouseButtonEvent event){return super.mouseReleased(logical(event));}
    @Override public boolean mouseDragged(MouseButtonEvent event,double dx,double dy){return super.mouseDragged(logical(event),dx/canvas.scale(),dy/canvas.scale());}
    @Override public void mouseMoved(double x,double y){super.mouseMoved(canvas.logicalX(x),canvas.logicalY(y));}
    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical){return super.mouseScrolled(canvas.logicalX(x),canvas.logicalY(y),horizontal,vertical);}
    @Override public void onClose(){minecraft.setScreen(parent);}
    @Override public boolean isPauseScreen(){return false;}
}
