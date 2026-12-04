package dev.expertpvp.screens;

import dev.expertpvp.i18n.UiText;
import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.appearance.*;
import static dev.expertpvp.appearance.AppearanceState.Token.*;
import dev.expertpvp.replay.storage.library.ReplayStorageService.RecordingInfo;
import dev.expertpvp.replay.storage.library.StorageModel.*;
import dev.expertpvp.visual.*;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import java.util.*;

/** Persistent recording details, including standalone and recovered files with no invented analytics. */
public final class ReplayRecordScreen extends Screen {
    public interface Actions {
        View view();List<RecordingInfo> recordings();String status();boolean busy();
        void play(Screen parent,UUID recordingId);void recover(UUID recordingId,long revision);
        void save();void delete();void export(Screen parent);void closed();
    }
    private final Screen parent;private final ExpertPvPClient app;private final Actions actions;
    private int selected,page;private long shownRevision=-1;private boolean shownBusy;
    private UiViewport canvas;
    public ReplayRecordScreen(Screen parent,ExpertPvPClient app,Actions actions){super(Component.literal(UiText.tr("expertpvp.ui.match_recording_9bbe3db3")));this.parent=parent;this.app=app;this.actions=actions;}
    private GlassButton button(int x,int y,int w,String label,Runnable action){var button=new GlassButton(x,y,w,24,Component.literal(label),action,()->app.config().get());addRenderableWidget(button);return button;}
    @Override protected void init(){
        clearWidgets();canvas=ReplayScreenLayout.fit(ReplayScreenLayout.Kind.RECORD,width,height);int width=canvas.canvasWidth(),height=canvas.canvasHeight();View view=actions.view();shownRevision=view.revision();shownBusy=actions.busy();var recordings=actions.recordings();selected=Math.clamp(selected,0,Math.max(0,recordings.size()-1));
        int x=Math.max(12,width/2-210),w=Math.min(420,width-24),count=Math.max(1,(height-204)/28);page=Math.clamp(page,0,Math.max(0,(recordings.size()-1)/count));
        for(int i=page*count;i<Math.min(recordings.size(),(page+1)*count);i++){
            int row=i;var recording=recordings.get(i);String name=(selected==i?"› ":"")+recording.id().toString().substring(0,8)+" · "+state(recording);
            button(x,72+(i%count)*28,w,name,()->{selected=row;init();});
        }
        if(!recordings.isEmpty()){
            var recording=recordings.get(selected);
            if(!view.deleteRequested()&&recording.journalBytes()>=64&&(recording.publication()==Publication.READY||recording.publication()==Publication.RECOVERED_PARTIAL))button(x,height-104,w/2-4,UiText.tr("expertpvp.ui.open_3d_910486ec"),()->actions.play(this,recording.id())).active=!shownBusy&&(recording.operation()==Operation.NONE||recording.operation()==Operation.SAVE_PENDING_MOVE);
            if(recording.publication()==Publication.RECOVERY_CANDIDATE)button(x,height-104,w/2-4,UiText.tr("expertpvp.ui.recover_a_copy_67d96c27"),()->actions.recover(recording.id(),recording.revision())).active=!shownBusy&&recording.operation()!=Operation.CLOSE_UNCERTAIN&&recording.operation()!=Operation.CLEANUP_PENDING;
        }
        button(x+w/2+4,height-104,w/2-4,ReplayTransferText.saveLabel(view.saved(),recordings),this::save).active=!shownBusy&&!recordings.isEmpty()&&recordings.stream().anyMatch(r->r.journalBytes()>=64||r.publication()==Publication.WRITING);
        button(x,height-74,w/2-4,UiText.tr("expertpvp.ui.delete_recording_5f3a3154"),()->minecraft.setScreen(new GlassConfirmScreen(this,Component.literal(UiText.tr("expertpvp.ui.delete_recording_statistics_and_notes_will_remain_1a48b4aa")),actions::delete,()->app.config().get()))).active=!shownBusy;
        button(x+w/2+4,height-74,w/2-4,UiText.tr("expertpvp.ui.export_d2ab5a1b"),()->actions.export(this)).active=!shownBusy;
        button(x,height-38,60,"‹",()->{page--;init();});button(x+66,height-38,w-132,UiText.tr("expertpvp.ui.close_a7a40336"),this::onClose);button(x+w-60,height-38,60,"›",()->{page++;init();});
    }
    private void save(){if(app.moduleSettings().get().askBeforeSave)minecraft.setScreen(new GlassConfirmScreen(this,Component.literal(UiText.tr("expertpvp.ui.save_this_recording_on_this_device_player_names_and__99d2a8c0")),actions::save,()->app.config().get()));else actions.save();}
    private static String state(RecordingInfo recording){if(recording.operation()==Operation.CLOSE_UNCERTAIN)return UiText.tr("expertpvp.ui.file_closure_unconfirmed_47727ffb");if(recording.operation()==Operation.CLEANUP_PENDING)return UiText.tr("expertpvp.ui.pending_deletion_757a2d4e");if(recording.operation()==Operation.SAVE_PENDING_MOVE)return UiText.tr("expertpvp.ui.protected_pending_move_a349e8f8");if(recording.operation()==Operation.IMPORTING)return UiText.tr("expertpvp.ui.importing_044ca3d6");if(recording.journalBytes()==0&&recording.publication()==Publication.READY)return UiText.tr("expertpvp.ui.recording_deleted_match_data_retained_f9d959d7");return switch(recording.publication()){
        case READY->recording.placement()==Placement.SAVED?UiText.tr("expertpvp.ui.saved_14da4d45"):UiText.tr("expertpvp.ui.temporary_13f3ffd6");
        case RECOVERED_PARTIAL->UiText.tr("expertpvp.ui.partially_recovered_f38ed556");case RECOVERY_CANDIDATE->UiText.tr("expertpvp.ui.recovery_available_8d549ee0");
        case WRITING->UiText.tr("expertpvp.ui.recording_incomplete_a247b091");case INVALID->UiText.tr("expertpvp.ui.data_unavailable_972da1c9");
    };}
    @Override public void tick(){if(actions.view().revision()!=shownRevision||actions.busy()!=shownBusy)init();}
    @Override public void render(GuiGraphics gui,int mx,int my,float delta){try(var scope=ThemeManager.scope(app.config().get(),"library",null)){
        gui.fill(0,0,width,height,ThemeManager.color(BACKGROUND,0xFF080E19));gui.pose().pushMatrix();try{gui.pose().translate((float)canvas.offsetX(),(float)canvas.offsetY());gui.pose().scale((float)canvas.scale(),(float)canvas.scale());int width=canvas.canvasWidth(),height=canvas.canvasHeight();gui.drawCenteredString(font,title,width/2,18,ThemeManager.textColor(0xFFF0F1FA));
        String detail=actions.view().grouping()==null?UiText.tr("expertpvp.ui.standalone_recording_no_combat_statistics_added_0673c84a"):actions.view().grouping().rounds().size()+UiText.tr("expertpvp.ui.rounds_original_events_retained_f721635c");
        gui.drawCenteredString(font,detail,width/2,38,ThemeManager.color(TEXT_SECONDARY,0xFFB8C9DA));
        String status=actions.busy()?UiText.tr("expertpvp.ui.operation_in_progress_a449bb11"):actions.status();if(!status.isBlank())gui.drawCenteredString(font,font.plainSubstrByWidth(status,width-24),width/2,height-126,ThemeManager.color(WARN,0xFFFFCD75));
        super.render(gui,(int)canvas.logicalX(mx),(int)canvas.logicalY(my),delta);}finally{gui.pose().popMatrix();}
    }}
    private MouseButtonEvent logical(MouseButtonEvent event){return new MouseButtonEvent(canvas.logicalX(event.x()),canvas.logicalY(event.y()),event.buttonInfo());}
    @Override public boolean mouseClicked(MouseButtonEvent event,boolean twice){return super.mouseClicked(logical(event),twice);}
    @Override public boolean mouseReleased(MouseButtonEvent event){return super.mouseReleased(logical(event));}
    @Override public boolean mouseDragged(MouseButtonEvent event,double dx,double dy){return super.mouseDragged(logical(event),dx/canvas.scale(),dy/canvas.scale());}
    @Override public void mouseMoved(double x,double y){super.mouseMoved(canvas.logicalX(x),canvas.logicalY(y));}
    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical){return super.mouseScrolled(canvas.logicalX(x),canvas.logicalY(y),horizontal,vertical);}
    @Override public void onClose(){actions.closed();minecraft.setScreen(parent instanceof CombatReviewScreen review&&review.closed()?null:parent);}
    @Override public boolean isPauseScreen(){return false;}
}
