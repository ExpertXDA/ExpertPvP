package dev.expertpvp.screens;

import dev.expertpvp.i18n.UiText;
import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.music.*;
import dev.expertpvp.visual.*;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import java.util.*;

/** Full screen local transport. No account UI, playlists or hidden provider fallbacks. */
public final class MusicScreen extends Screen {
    private final Screen parent;private final ExpertPvPClient app;
    private GlassButton play,previous,next,repeat,shuffle;
    private final List<GlassButton> sources=new ArrayList<>();
    private List<String> sourceKeys=List.of();private int page;
    private long lastFrame;private double wavePhase;private float waveActivity;
    private int left,cardX,cardY,cardW,cardH,seekX,seekY,seekWidth;
    public MusicScreen(Screen parent,ExpertPvPClient app){super(Component.literal("ExpertMusic"));this.parent=parent;this.app=app;}
    private GlassButton button(int x,int y,int w,String text,Runnable action){return addRenderableWidget(new GlassButton(x,y,w,22,Component.literal(text),action,()->app.config().get()));}
    @Override protected void init(){
        clearWidgets();sources.clear();left=Math.min(158,width/3);cardX=left+20;cardY=53;cardW=Math.max(100,width-cardX-16);cardH=Math.max(80,height-104);
        button(12,12,100,UiText.tr("expertpvp.ui.back_b53ae466"),this::onClose);
        button(width-114,12,102,app.config().get().musicEnabled?UiText.tr("expertpvp.ui.module_on_626516c2"):UiText.tr("expertpvp.ui.module_off_e22030f7"),()->{app.config().get().musicEnabled=!app.config().get().musicEnabled;app.config().save();app.music().tick(app.config().get().musicEnabled);init();});
        button(12,height-32,Math.min(145,width/3-4),UiText.tr("expertpvp.ui.hud_placement_5dfe685a"),()->minecraft.setScreen(new HudEditorScreen(this,app,app.config().get(),app::applyLegacyConfig)));
        int center=cardX+cardW/2,controlsY=cardY+cardH-43;
        int total=Math.min(186,cardW-16),side=Math.max(20,total/4),middle=total-2*side-12,start=center-total/2;
        previous=button(start,controlsY,side,"|‹",()->app.music().command("previous"));
        play=button(start+side+6,controlsY,middle,"Play / Pause",()->{var t=app.music().view().track();if(t!=null)app.music().command(t.state().equals("Playing")?"pause":"play");});
        next=button(start+side+middle+12,controlsY,side,"›|",()->app.music().command("next"));
        repeat=button(cardX,height-32,Math.max(65,cardW/2-4),UiText.tr("expertpvp.ui.repeat_4096048c"),()->{var t=app.music().view().track();if(t!=null)app.music().command("repeat",Map.of("mode",t.repeat().equals("None")?"Track":t.repeat().equals("Track")?"List":"None"));});
        shuffle=button(cardX+cardW/2+4,height-32,Math.max(65,cardW/2-4),UiText.tr("expertpvp.ui.shuffle_7dffa893"),()->{var t=app.music().view().track();if(t!=null)app.music().command("shuffle",Map.of("enabled",!Boolean.TRUE.equals(t.shuffle())));});
        var list=app.music().view().sources();sourceKeys=list.stream().map(MusicService.Source::key).toList();int capacity=Math.max(1,(height-120)/29);page=Math.clamp(page,0,Math.max(0,(list.size()-1)/capacity));
        for(int i=page*capacity;i<Math.min(list.size(),(page+1)*capacity);i++){var source=list.get(i);sources.add(button(12,65+(i-page*capacity)*29,left-12,source.label()+" · "+(i+1),()->app.music().select(source.key())));}
        if(list.size()>capacity)button(12,height-62,left-12,UiText.tr("expertpvp.ui.sources_08ec104f"),()->{page=(page+1)%((list.size()+capacity-1)/capacity);init();});
        seekX=cardX+16;seekWidth=cardW-32;seekY=controlsY-19;updateButtons();
    }
    private void updateButtons(){var t=app.music().view().track();play.active=t!=null&&t.can(t.state().equals("Playing")?"pause":"play");play.setMessage(Component.literal(t!=null&&t.state().equals("Playing")?UiText.tr("expertpvp.ui.pause_65530fd4"):UiText.tr("expertpvp.ui.play_0f893590")));previous.active=t!=null&&t.can("previous");next.active=t!=null&&t.can("next");repeat.active=t!=null&&t.can("repeat")&&!t.repeat().isEmpty();shuffle.active=t!=null&&t.can("shuffle")&&t.shuffle()!=null;repeat.setMessage(Component.literal(UiText.tr("expertpvp.ui.repeat_d3c3fca0")+(t==null||t.repeat().isEmpty()?"—":t.repeat())));shuffle.setMessage(Component.literal(UiText.tr("expertpvp.ui.shuffle_76162af8")+(t==null||t.shuffle()==null?"—":t.shuffle()?UiText.tr("expertpvp.ui.yes_cdc5ed90"):UiText.tr("expertpvp.ui.no_dc9337ff"))));}
    @Override public void tick(){if(!sourceKeys.equals(app.music().view().sources().stream().map(MusicService.Source::key).toList()))init();updateButtons();}
    @Override public void render(GuiGraphics g,int mx,int my,float delta){
        var c=app.config().get();var v=app.music().view();var t=v.track();
        try(var theme=ThemeManager.scope(c,"music",null)){
            g.fillGradient(0,0,width,height,0xA5060D19,0xC5121B30);
            GlassRenderer.panel(g,cardX,cardY,cardW,cardH,c.theme,1,c.accent,c.secondaryAccent,c.shadows);
            g.drawCenteredString(font,"EXPERT MUSIC",width/2,18,ThemeManager.textColor(0xFFE8F8FF));
            g.drawString(font,UiText.tr("expertpvp.ui.sources_f26ba9df"),12,46,0xFF93B6CA,false);
            int artSize=Math.max(24,Math.min(82,cardH-140));int artX=cardX+cardW/2-artSize/2;
            boolean compact=height<240;
            if(!compact)MusicArt.draw(g,t,artX,cardY+10,artSize,c.accent);
            int titleY=compact?cardY+6:cardY+artSize+18;
            g.drawCenteredString(font,font.plainSubstrByWidth(t==null?UiText.tr("expertpvp.ui.your_music_close_by_3df65609"):t.title(),cardW-24),cardX+cardW/2,titleY,0xFFEFF9FF);
            if(!compact)g.drawCenteredString(font,font.plainSubstrByWidth(t==null?UiText.localize(v.status()):t.artist(),cardW-24),cardX+cardW/2,titleY+14,0xFF9FBAD0);
            boolean seek=t!=null&&t.can("seek")&&t.duration()>0;
            long now=System.nanoTime();double dt=lastFrame==0?.016:Math.clamp((now-lastFrame)/1e9,0,.1);lastFrame=now;
            waveActivity=AnimationEngine.approach(waveActivity,t!=null&&t.state().equals("Playing")?1:0,dt,.25,ThemeManager.animate(c));
            if(ThemeManager.animate(c))wavePhase+=dt*waveActivity;
            MusicWave.draw(g,seekX,seekY,seekWidth,compact?2:7,wavePhase,waveActivity,1,c.accent);
            g.fill(seekX,seekY,seekX+seekWidth,seekY+3,0x374A91B8);
            if(t!=null&&t.duration()>0){int pos=seekX+(int)(seekWidth*t.current()/t.duration());g.fill(seekX,seekY,pos,seekY+3,(seek?0xFF000000:0x55000000)|c.accent);if(seek)GlassRenderer.rounded(g,pos-2,seekY-2,6,7,3,0xFFDDF7FF);}
            String time=t==null||t.duration()<=0?"--:--   /   --:--":MusicService.time(t.current())+"   /   "+MusicService.time(t.duration());
            if(!compact)g.drawCenteredString(font,time,cardX+cardW/2,seekY-18,0xFF91B3C9);
            super.render(g,mx,my,delta);
            if(t!=null){int base=page*Math.max(1,(height-120)/29);for(int i=0;i<sources.size();i++)if(base+i<sourceKeys.size()&&sourceKeys.get(base+i).equals(t.source().key())){var row=sources.get(i);GlassRenderer.rounded(g,row.getX()-3,row.getY()+5,2,12,1,0xFF000000|c.accent);}}
            if(!v.status().isEmpty()&&t!=null)g.drawCenteredString(font,UiText.localize(v.status()),cardX+cardW/2,cardY+cardH-12,0xFF91B3C9);
            if(mx>=seekX&&mx<=seekX+seekWidth&&Math.abs(my-seekY)<8&&!seek)g.drawCenteredString(font,UiText.tr("expertpvp.ui.this_source_does_not_support_seeking_b750df75"),width/2,height-45,0xFFA6C7DE);
        }
    }
    @Override public boolean mouseClicked(MouseButtonEvent event,boolean doubleClick){var t=app.music().view().track();if(event.button()==0&&t!=null&&t.can("seek")&&t.duration()>0&&event.x()>=seekX&&event.x()<=seekX+seekWidth&&Math.abs(event.y()-seekY)<8){double target=Math.clamp((event.x()-seekX)/seekWidth,0,1)*t.duration();app.music().command("seek",Map.of("position100ns",Long.toString(Math.round(target*1e7))));return true;}return super.mouseClicked(event,doubleClick);}
    @Override public void onClose(){minecraft.setScreen(parent);}
    @Override public boolean isPauseScreen(){return false;}
}
