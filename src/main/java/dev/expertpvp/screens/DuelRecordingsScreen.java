package dev.expertpvp.screens;

import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.duel.*;
import net.minecraft.client.gui.screens.Screen;
import java.util.function.Consumer;

final class DuelRecordingsScreen extends DuelScreen {
    private final Consumer<DuelRecording> open;
    DuelRecordingsScreen(Screen parent,ExpertPvPClient app,Consumer<DuelRecording> open){super(parent,app,"duel.recordings");this.open=open;}
    @Override protected void init(){
        form.clear();formWidth=width-24;footer();
        if(app.recorder().last()!=null)action(tr("duel.record.last"),()->open.accept(app.recorder().last()));
        try{
            var paths=app.duelWorkspace().recordings();
            if(paths.isEmpty()&&app.recorder().last()==null)info(tr("duel.recordings.empty"));
            for(var path:paths){
                var data=app.duelWorkspace().loadRecording(path);
                String date;
                try{date=java.time.format.DateTimeFormatter.ofPattern("dd.MM HH:mm").withZone(java.time.ZoneId.systemDefault()).format(java.time.Instant.parse(data.created));}
                catch(Exception ex){date=data.created;}
                action(data.server+" · "+date+" · "+data.rows.size(),()->{
                    app.recorder().last(data);open.accept(data);
                });
            }
        }catch(Exception ex){status=tr("duel.error",ex.getMessage());}
        positionForm();
    }
}
