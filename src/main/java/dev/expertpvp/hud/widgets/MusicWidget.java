package dev.expertpvp.hud.widgets;

import dev.expertpvp.i18n.UiText;
import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.core.*;
import dev.expertpvp.hud.HudElement;
import dev.expertpvp.music.*;

public final class MusicWidget implements HudElement {
    private float activity;
    private double phase;
    public String id(){return "music";}
    public int width(ClientConfig c,ClientState s){return 174;}
    public int height(ClientConfig c,ClientState s){return 54;}
    public void render(Context r){
        var service=ExpertPvPClient.instance().music();var view=service.view();var track=view.track();
        if(!r.preview()&&(!view.enabled()||track==null))return;
        r.panel(174,54);MusicArt.draw(r.g(),track,6,6,34,r.config().accent);
        String title=track==null?"ExpertMusic Mini":track.title().isBlank()?UiText.tr("expertpvp.ui.untitled_f5db3a12"):track.title();
        String artist=track==null?UiText.tr("expertpvp.ui.spotify_yandex_browser_cc66000f"):track.artist();
        r.type(r.mc().font.plainSubstrByWidth(title,156),47,8,.76f,0xFFF2FAFF);
        r.type(r.mc().font.plainSubstrByWidth(artist,184),47,20,.64f,0xFFA8BDCE);
        boolean playing=track!=null&&track.state().equals("Playing");
        activity=dev.expertpvp.visual.AnimationEngine.approach(activity,playing?1:0,r.dt(),.25,r.animate());
        if(r.animate())phase+=Math.min(.1,r.dt())*activity;
        MusicWave.draw(r.g(),47,39,119,8,phase,activity,r.opacity(),r.config().accent);
        int accent=r.color(0xFF000000|r.config().accent);r.g().fill(47,39,166,40,r.color(0x2948CFFF));
        if(track!=null&&track.duration()>0)r.g().fill(47,39,47+(int)(119*track.current()/track.duration()),40,accent);
    }
}
