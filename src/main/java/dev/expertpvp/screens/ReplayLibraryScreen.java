package dev.expertpvp.screens;

import dev.expertpvp.i18n.UiText;
import dev.expertpvp.appearance.*;
import dev.expertpvp.core.*;
import dev.expertpvp.visual.*;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import java.util.*;

/** Closed sessions and explicit independent collection consent. No world snapshot is taken by this menu. */
public final class ReplayLibraryScreen extends Screen {
    private final Screen parent;private final ExpertPvPClient app;
    private UiViewport canvas;private int page;private List<ReplayUiCoordinator.Entry> entries=List.of();
    private String notice="";
    private boolean requested;
    private final Map<String,ControlRect> controls=new LinkedHashMap<>();
    public ReplayLibraryScreen(Screen parent,ExpertPvPClient app){super(Component.literal(UiText.tr("expertpvp.ui.combat_and_replays_3674c451")));this.parent=parent;this.app=app;}
    public Map<String,ControlRect> controls(){var result=new LinkedHashMap<String,ControlRect>();controls.forEach((id,r)->result.put(id,canvas.actual(r)));return Map.copyOf(result);}
    @Override protected void init(){
        clearWidgets();controls.clear();canvas=UiViewport.fit(width,height);int w=canvas.canvasWidth(),h=canvas.canvasHeight();
        if(!requested){requested=true;app.replayUi().refreshLibrary();}
        var settings=app.moduleSettings().get();
        button("back",w-84,10,72,UiText.tr("expertpvp.ui.back_1a9fb1f3"),this::onClose);
        button("storage-settings",w-170,10,80,UiText.tr("expertpvp.ui.storage_349065e9"),()->minecraft.setScreen(new ReplayStorageSettingsScreen(this,app)));
        button("analytics",12,48,(w-30)/2,UiText.tr("expertpvp.ui.analytics_21ff6952")+(settings.analyticsEnabled?UiText.tr("expertpvp.ui.on_e5a79b92"):UiText.tr("expertpvp.ui.off_645c2808")),()->{var next=app.moduleSettings().get();next.analyticsEnabled=!next.analyticsEnabled;app.applyModuleSettings(next);init();});
        button("recording",18+(w-30)/2,48,(w-30)/2,UiText.tr("expertpvp.ui.recording_7e95af29")+(settings.recordingEnabled?UiText.tr("expertpvp.ui.on_e5a79b92"):UiText.tr("expertpvp.ui.off_645c2808")),()->{var next=app.moduleSettings().get();next.recordingEnabled=!next.recordingEnabled;app.applyModuleSettings(next);init();});
        button("auto-open",12,77,w-24,UiText.tr("expertpvp.ui.post_match_window_e8f0fcdd")+(settings.autoOpenReview?UiText.tr("expertpvp.ui.on_e5a79b92"):UiText.tr("expertpvp.ui.off_645c2808")),()->{var next=app.moduleSettings().get();next.autoOpenReview=!next.autoOpenReview;app.applyModuleSettings(next);init();});
        entries=app.replayUi().entries();int count=Math.max(1,(h-178)/35);page=Math.clamp(page,0,Math.max(0,(entries.size()-1)/count));
        for(int i=0;i<count&&page*count+i<entries.size();i++){
            var entry=entries.get(page*count+i);int y=133+i*35;
            String kind=entry.analytics()&&entry.recording()?UiText.tr("expertpvp.ui.statistics_replay_f5c761cd"):entry.analytics()?UiText.tr("expertpvp.ui.statistics_fe024288"):UiText.tr("expertpvp.ui.replay_d1db82d8");
            String label=(entry.imported()?UiText.tr("expertpvp.ui.imported_untrusted_label_8009a38d")+" · ":"")+kind+" · "+entry.rounds()+UiText.tr("expertpvp.ui.rounds_1deb0b02")+entry.matchId().toString().substring(0,8)+(entry.partial()?UiText.tr("expertpvp.ui.partial_8d283300"):"")+(entry.saved()?UiText.tr("expertpvp.ui.protected_053e97ee"):"");
            button("match-"+entry.matchId(),12,y,w-24,label,()->app.replayUi().openReview(this,entry.matchId()));
        }
        button("previous",12,h-32,48,"‹",()->{if(page>0)page--;else app.replayUi().previousLibraryPage();init();});
        button("refresh",66,h-32,Math.max(80,(w-156)/2),UiText.tr("expertpvp.ui.refresh_603e460b"),()->{app.replayUi().refreshLibrary();init();});
        button("import",72+Math.max(80,(w-156)/2),h-32,Math.max(80,(w-156)/2),UiText.tr("expertpvp.ui.import_6e5142c4"),()->app.openReplayImport(this));
        button("next",w-60,h-32,48,"›",()->{int per=Math.max(1,(h-178)/35);if((page+1)*per>=entries.size()&&app.replayUi().hasMoreLibraryPages()){page=0;app.replayUi().nextLibraryPage();}else page++;init();});
    }
    @Override public void tick(){if(!app.replayUi().entries().equals(entries))init();}
    private void button(String id,int x,int y,int w,String label,Runnable action){controls.put(id,new ControlRect(x,y,w,23));addRenderableWidget(new GlassButton(x,y,w,23,Component.literal(label),()->{try{action.run();notice="";}catch(RuntimeException failure){notice=failure.getMessage()==null?UiText.tr("expertpvp.ui.could_not_apply_settings_e795d3c9"):failure.getMessage();}},()->ThemeEngine.legacyDraft(app.appearance().get(),app.config().get(),null,"library",null)));}
    @Override public void render(GuiGraphics gui,int mx,int my,float delta){try(var scope=ThemeManager.scope(app.config().get(),"library",null)){
        gui.fill(0,0,width,height,ThemeManager.color(AppearanceState.Token.BACKGROUND,0xFF080E19));gui.pose().pushMatrix();gui.pose().translate((float)canvas.offsetX(),(float)canvas.offsetY());gui.pose().scale((float)canvas.scale(),(float)canvas.scale());
        int w=canvas.canvasWidth(),h=canvas.canvasHeight();gui.drawString(font,title,14,18,ThemeManager.textColor(0xFFF0F1FA),false);
        gui.drawString(font,UiText.tr("expertpvp.ui.recording_uses_memory_and_disk_data_is_stored_locall_e5263eec"),12,108,0xFFB8C9DA,false);
        if(entries.isEmpty())gui.drawCenteredString(font,UiText.tr("expertpvp.ui.completed_matches_with_data_will_appear_here_a4df5fee"),w/2,146,0xFFB8C9DA);
        String status=notice.isBlank()?app.replayUi().status():notice;if(!status.isBlank())gui.drawString(font,font.plainSubstrByWidth(status,w-24),12,h-47,0xFFFFCD75,false);
        super.render(gui,(int)canvas.logicalX(mx),(int)canvas.logicalY(my),delta);gui.pose().popMatrix();
    }}
    private MouseButtonEvent logical(MouseButtonEvent event){return new MouseButtonEvent(canvas.logicalX(event.x()),canvas.logicalY(event.y()),event.buttonInfo());}
    @Override public boolean mouseClicked(MouseButtonEvent event,boolean twice){return super.mouseClicked(logical(event),twice);}
    @Override public boolean mouseReleased(MouseButtonEvent event){return super.mouseReleased(logical(event));}
    @Override public void onClose(){minecraft.setScreen(parent);}@Override public boolean isPauseScreen(){return false;}
}
