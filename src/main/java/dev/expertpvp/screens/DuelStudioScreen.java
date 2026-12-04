package dev.expertpvp.screens;

import dev.expertpvp.visual.ThemeManager;

import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.duel.*;
import dev.expertpvp.visual.*;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import java.nio.file.Path;
import java.util.*;

public final class DuelStudioScreen extends DuelScreen {
    private DuelProfiles draft;
    private String saved;
    private int selected,navScroll;
    private final List<GlassButton> navigation=new ArrayList<>();
    public DuelStudioScreen(Screen parent,ExpertPvPClient app){
        super(parent,app,"duel.studio");draft=DuelWorkspace.copy(app.duelWorkspace().config());saved=json();
        var active=app.duels().server();if(active!=null)for(int i=0;i<draft.servers.size();i++)if(draft.servers.get(i).id.equals(active.id))selected=i;
    }
    public DuelProfiles draft(){return draft;}
    private String json(){return dev.expertpvp.config.ConfigManager.JSON.toJson(draft);}
    public ServerDuelProfile selectedProfile(){return draft.servers.isEmpty()?null:draft.servers.get(Math.clamp(selected,0,draft.servers.size()-1));}
    private void rebuild(){rebuildWidgets();}
    @Override protected void init(){
        form.clear();navigation.clear();formX=Math.min(154,Math.max(110,width/4));formWidth=width-formX-14;formTop=62;
        for(int i=0;i<draft.servers.size();i++){
            int index=i;var p=draft.servers.get(i);
            navigation.add(button(12,64+i*24,formX-25,21,p.name,()->{selected=index;formScroll=0;status="";rebuild();}));
        }
        button(12,height-88,formX-25,22,tr("duel.profile.new"),this::newProfile);
        button(12,height-60,formX-25,22,tr("duel.recordings"),this::recent);
        footer();
        button(width-112,height-32,100,22,tr("apply"),this::apply);
        var p=selectedProfile();
        if(p==null){info(tr("duel.profile.empty"));positionForm();return;}
        field(tr("duel.profile.name"),p.name,64,v->{p.name=v;if(selected<navigation.size())navigation.get(selected).setMessage(Component.literal(v));});
        field(tr("duel.profile.address"),String.join(", ",p.addresses),512,v->p.addresses=new ArrayList<>(Arrays.stream(v.split("[,;\\s]+")).filter(s->!s.isBlank()).toList()));
        toggle(tr("duel.profile.enabled"),()->p.enabled,v->p.enabled=v);
        action(tr(app.recorder().active()?"duel.record.stop":"duel.record.start"),()->{
            if(app.recorder().active())app.finishRecording(true);
            else if(!app.beginRecording(this))status=tr("duel.record.need_world");
        });
        if(app.recorder().last()!=null)action(tr("duel.record.last"),()->openTimeline(app.recorder().last()));
        choice(tr("duel.sequence"),p.sequence,ServerDuelProfile.Sequence.values(),v->p.sequence=v,"sequence");
        info(tr(p.reviewed?"duel.profile.reviewed":"duel.profile.unreviewed"));
        choice(tr("duel.notify.at"),p.notification.notifyAt,ServerDuelProfile.NotifyAt.values(),v->p.notification.notifyAt=v,"notify_at");
        action(tr("duel.notification.preview"),()->app.previewNotification(p.notification));
        toggle(tr("duel.notify.sound"),()->p.notification.sound,v->p.notification.sound=v);
        choice(tr("sound"),p.notification.tone,dev.expertpvp.config.ClientConfig.Sound.values(),v->p.notification.tone=v,"sound");
        action(tr("duel.sound.preview"),()->{
            var options=dev.expertpvp.config.ConfigManager.JSON.fromJson(dev.expertpvp.config.ConfigManager.JSON.toJson(p.notification),ServerDuelProfile.Notification.class);
            options.sound=true;options.visual=false;app.previewNotification(options);
        });
        slider(tr("duel.volume"),p.notification.volume,0,1,.01,v->p.notification.volume=(float)v);
        info(tr("duel.volume.independent"));
        slider(tr("duel.sound.pitch"),p.notification.pitch,.65,1.5,.05,v->p.notification.pitch=(float)v);
        toggle(tr("duel.notify.visual"),()->p.notification.visual,v->p.notification.visual=v);
        slider(tr("duel.notify.duration"),p.notification.durationMillis,400,1500,50,v->p.notification.durationMillis=(int)v);
        slider(tr("duel.notify.intensity"),p.notification.intensity,.1,1,.05,v->p.notification.intensity=(float)v);
        toggle(tr("duel.notify.rounds"),()->p.notification.rounds,v->p.notification.rounds=v);
        info(tr("duel.rules.count",p.rules.size()));
        action(tr("duel.rule.new"),()->editRule(p,null));
        for(var rule:p.rules){
            String text=label("role",rule.role)+" · "+rule.pattern;
            action((rule.enabled?"":"○ ")+text,()->editRule(p,rule));
        }
        action(tr("duel.profile.export"),()->{
            try{app.duelWorkspace().exportProfile(p);status=tr("duel.profile.exported");}
            catch(Exception ex){status=tr("duel.error",ex.getMessage());}
        });
        action(tr("duel.state.reset"),()->{app.duels().reset();status=tr("duel.state.reset_done");});
        action(tr("duel.profile.delete"),()->minecraft.setScreen(new GlassConfirmScreen(this,Component.translatable("expertpvp.duel.profile.delete_confirm",p.name),()->{
            draft.servers.remove(p);selected=0;rebuild();
        },app.config()::get)));
        positionForm();positionNavigation();
    }
    private void newProfile(){
        if(draft.servers.size()>=32){status=tr("duel.error","profiles_limit");return;}
        var p=new ServerDuelProfile();p.name=tr("duel.profile.new_name");
        if(!app.serverAddress().isBlank())p.addresses.add(app.serverAddress());
        draft.servers.add(p);selected=draft.servers.size()-1;formScroll=0;rebuild();
    }
    private void editRule(ServerDuelProfile p,ServerDuelProfile.Rule rule){
        minecraft.setScreen(new DuelRuleScreen(this,app,rule,p,updated->{
            if(rule==null)p.rules.add(updated);else p.rules.set(p.rules.indexOf(rule),updated);rebuild();
        },()->{p.rules.remove(rule);rebuild();}));
    }
    public void openTimeline(DuelRecording data){
        if(data==null)return;
        minecraft.setScreen(new DuelTimelineScreen(this,app,DuelWorkspace.copy(data),rows->{
            ServerDuelProfile target=selectedProfile();
            if(target==null||target.addresses.stream().noneMatch(a->ServerAddressMatcher.score(a,data.server)>=0)){
                target=new ServerDuelProfile();target.name=data.server;target.addresses.add(data.server);draft.servers.add(target);selected=draft.servers.size()-1;
            }
            Set<String> seen=new HashSet<>();for(var r:target.rules)seen.add(key(r));
            for(var r:rows)if(seen.add(key(r)))target.rules.add(r);
            if(rows.stream().anyMatch(r->r.role==DuelEvent.Role.MATCH_ACCEPTED))target.notification.notifyAt=ServerDuelProfile.NotifyAt.ACCEPTED;
            target.reviewed|=rows.stream().anyMatch(r->r.role==DuelEvent.Role.MATCH_START||r.role==DuelEvent.Role.MATCH_ACCEPTED);
            formScroll=0;status=tr("duel.rules.pending",rows.size());rebuild();
        }));
    }
    private static String key(ServerDuelProfile.Rule r){return r.source+":"+r.change+":"+r.role+":"+r.match+":"+r.pattern;}
    private void recent(){minecraft.setScreen(new DuelRecordingsScreen(this,app,this::openTimeline));}
    private void apply(){
        try{app.applyDuelProfiles(draft);saved=json();status=tr("saved");}
        catch(Exception ex){status=tr("duel.error",ex.getMessage());}
    }
    private void positionNavigation(){
        int visible=Math.max(1,(height-160)/24);navScroll=Math.clamp(navScroll,0,Math.max(0,navigation.size()-visible));
        for(int i=0;i<navigation.size();i++){var b=navigation.get(i);b.setY(64+(i-navScroll)*24);b.visible=i>=navScroll&&i<navScroll+visible;}
    }
    @Override public boolean mouseScrolled(double x,double y,double h,double v){
        if(x<formX){navScroll-=(int)v;positionNavigation();return true;}return super.mouseScrolled(x,y,h,v);
    }
    @Override public void onFilesDrop(List<Path> paths){
        if(paths.size()!=1)return;
        try{
            var incoming=app.duelWorkspace().importProfiles(paths.getFirst());
            boolean conflict=incoming.stream().anyMatch(p->draft.servers.stream().anyMatch(existing->sameServer(existing,p)));
            Runnable merge=()->{
                try{
                    var next=DuelWorkspace.copy(draft);
                    for(var imported:incoming){
                        var p=dev.expertpvp.config.ConfigManager.JSON.fromJson(dev.expertpvp.config.ConfigManager.JSON.toJson(imported),ServerDuelProfile.class);
                        p.reviewed=false;
                        int replace=-1;for(int i=0;i<next.servers.size();i++)if(sameServer(next.servers.get(i),p)){replace=i;break;}
                        if(replace>=0){p.id=next.servers.get(replace).id;next.servers.set(replace,p);selected=replace;}
                        else{p.id=UUID.randomUUID().toString();next.servers.add(p);selected=next.servers.size()-1;}
                    }
                    next.validate();draft=next;formScroll=0;status=tr("duel.profile.imported");rebuild();
                }catch(Exception ex){status=tr("duel.error",ex.getMessage());}
            };
            if(conflict)minecraft.setScreen(new GlassConfirmScreen(this,Component.translatable("expertpvp.duel.profile.replace_confirm"),merge,app.config()::get));
            else merge.run();
        }catch(Exception ex){status=tr("duel.error",ex.getMessage());}
    }
    private static boolean sameServer(ServerDuelProfile a,ServerDuelProfile b){
        return a.id.equals(b.id)||a.addresses.stream().anyMatch(b.addresses::contains);
    }
    @Override public void render(GuiGraphics g,int mx,int my,float delta){
        try(var appearance=ThemeManager.scope(app.config().get(),"duel_studio",null)){
        backdrop(g,tr("duel.studio.subtitle"));
        if(selectedProfile()!=null)for(int i=0;i<navigation.size();i++)if(i==selected&&navigation.get(i).visible){
            var b=navigation.get(i);GlassRenderer.rounded(g,b.getX()-2,b.getY()-1,b.getWidth()+4,b.getHeight()+2,5,0x405DCFFF);
        }
        controls(g,mx,my,delta);
        popups(g,mx,my);if(!status.isBlank())small(g,status,12,height-43,width-24,0xFFFFC5DA,.78f);

        }
    }
    @Override public void onClose(){
        if(!saved.equals(json()))minecraft.setScreen(new GlassConfirmScreen(this,Component.translatable("expertpvp.duel.discard"),()->minecraft.setScreen(parent),app.config()::get));
        else super.onClose();
    }
}
