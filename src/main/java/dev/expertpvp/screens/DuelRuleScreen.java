package dev.expertpvp.screens;

import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.duel.*;
import dev.expertpvp.config.ConfigManager;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import java.util.function.Consumer;

final class DuelRuleScreen extends DuelScreen {
    private final ServerDuelProfile.Rule draft;
    private final ServerDuelProfile profile;
    private final Consumer<ServerDuelProfile.Rule> saved;
    private final Runnable deleted;
    private final boolean existing;
    private final boolean captured;
    DuelRuleScreen(Screen parent,ExpertPvPClient app,ServerDuelProfile.Rule rule,ServerDuelProfile profile,Consumer<ServerDuelProfile.Rule> saved,Runnable deleted){
        this(parent,app,rule,profile,saved,deleted,false);
    }
    DuelRuleScreen(Screen parent,ExpertPvPClient app,ServerDuelProfile.Rule rule,ServerDuelProfile profile,Consumer<ServerDuelProfile.Rule> saved,Runnable deleted,boolean captured){
        super(parent,app,"duel.rule.edit");this.profile=profile;this.saved=saved;this.deleted=deleted;existing=rule!=null;this.captured=captured;
        draft=rule==null?new ServerDuelProfile.Rule(DuelEvent.Source.SYSTEM,DuelEvent.Role.MATCH_START,"",ServerDuelProfile.Match.CONTAINS)
                :ConfigManager.JSON.fromJson(ConfigManager.JSON.toJson(rule),ServerDuelProfile.Rule.class);
    }
    @Override protected void init(){
        form.clear();formWidth=width-24;footer();
        field(tr("duel.pattern"),draft.pattern,256,v->draft.pattern=v);
        choice(tr("duel.role"),draft.role,DuelEvent.Role.values(),v->draft.role=v,"role");
        var sources=new DuelEvent.Source[]{DuelEvent.Source.SYSTEM,DuelEvent.Source.TITLE,DuelEvent.Source.SUBTITLE,DuelEvent.Source.ACTIONBAR,DuelEvent.Source.SCOREBOARD};
        if(!captured){
            choice(tr("duel.source"),draft.source,sources,v->{
                draft.source=v;if(v==DuelEvent.Source.SYSTEM||v==DuelEvent.Source.ACTIONBAR)draft.change=DuelEvent.Change.APPEARED;
                rebuildWidgets();
            },"source");
            if(draft.source!=DuelEvent.Source.SYSTEM&&draft.source!=DuelEvent.Source.ACTIONBAR)
                choice(tr("duel.change"),draft.change,DuelEvent.Change.values(),v->draft.change=v,"change");
        }else info(label("source",draft.source)+" · "+label("change",draft.change));
        choice(tr("duel.match"),draft.match,ServerDuelProfile.Match.values(),v->draft.match=v,"match");
        if(!captured)toggle(tr("duel.rule.new_match"),()->draft.startsNewMatch,v->draft.startsNewMatch=v);
        if(!captured)toggle(tr("duel.rule.enabled"),()->draft.enabled,v->draft.enabled=v);
        info(tr("duel.pattern.tokens"));
        action(tr("duel.rule.test"),this::test);
        if(existing&&!captured)action(tr("duel.rule.delete"),()->minecraft.setScreen(new GlassConfirmScreen(this,Component.translatable("expertpvp.duel.rule.delete_confirm"),()->{deleted.run();minecraft.setScreen(parent);},app.config()::get)));
        button(width-112,height-32,100,22,tr("duel.rule.save"),()->{
            try{if(!captured||draft.role!=DuelEvent.Role.NONE)draft.compile();saved.accept(draft);minecraft.setScreen(parent);}
            catch(Exception ex){status=tr("duel.error",ex.getMessage());}
        });
        positionForm();
    }
    private void test(){
        try{
            var matcher=draft.compile();var data=app.recorder().last();int count=0;
            if(data!=null)for(var row:data.rows)if(row.source==draft.source&&row.change==draft.change&&matcher.matches(row.text,data.self,draft.match==ServerDuelProfile.Match.EXACT))count++;
            status=tr(data==null?"duel.recordings.empty":"duel.rule.matches",count);
        }catch(Exception ex){status=tr("duel.error",ex.getMessage());}
    }
}
