package dev.expertpvp.hud.widgets;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.appearance.AppearanceState.Token;
import dev.expertpvp.visual.ThemeManager;
import dev.expertpvp.core.ClientState;
import dev.expertpvp.hud.HudElement;
import dev.expertpvp.visual.*;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.Holder;
import net.minecraft.world.effect.*;
import java.util.*;

public final class EffectsWidget implements HudElement {
    private static final class Row {
        MobEffectInstance data;
        boolean live;
        long removed;
        final AnimationEngine.Channel fade=new AnimationEngine.Channel(),position=new AnimationEngine.Channel();
        final AnimationEngine.Channel expiry=new AnimationEngine.Channel();
        Object language;
        int lastSeconds=Integer.MIN_VALUE,lastLevel=-1;
        String title="",time="";
        Row(MobEffectInstance data){this.data=data;fade.reset(0);}
    }
    private final Map<Holder<MobEffect>,Row> rows=new LinkedHashMap<>();
    private List<MobEffectInstance> last=List.of();
    public String id(){return "effects";}
    private void sync(ClientState s){
        if(last==s.effects)return;last=s.effects;long now=System.nanoTime();
        for(Row row:rows.values())row.live=false;
        for(var effect:s.effects){var row=rows.computeIfAbsent(effect.getEffect(),k->new Row(effect));row.data=effect;row.live=true;row.removed=0;}
        for(Row row:rows.values())if(!row.live&&row.removed==0)row.removed=now;
    }
    private int count(ClientState s){sync(s);return Math.max(1,rows.size());}
    private int cell(ClientConfig c){return c.effectNames?148:80;}
    public int width(ClientConfig c,ClientState s){return c.effectsHorizontal?cell(c)*Math.min(4,count(s)):cell(c);}
    public int height(ClientConfig c,ClientState s){return c.effectsHorizontal?32*((count(s)+3)/4):32*count(s);}
    public void render(Context r){
        sync(r.state());long now=r.now();
        if(rows.isEmpty()){
            r.panel(cell(r.config()),30);r.type(I18n.get("expertpvp.effects.empty"),8,11,.85f,DesignTokens.QUIET);return;
        }
        int index=0;
        var iterator=rows.values().iterator();
        while(iterator.hasNext()){
            Row row=iterator.next();
            float fade=row.fade.update(row.live?1:0,now,DesignTokens.PANEL,r.animate());
            if(!row.live&&(!r.animate()||now-row.removed>300_000_000L)){iterator.remove();continue;}
            int target=index++;
            float pos=row.position.update(target,now,DesignTokens.PANEL,r.animate());
            float x=r.config().effectsHorizontal?(target%4)*cell(r.config()):0;
            float y=r.config().effectsHorizontal?(target/4)*32:pos*32;
            if(r.animate())x+=(1-fade)*5*r.config().effectIntensity;
            r.g().pose().pushMatrix();r.g().pose().translate(x,y);
            var c=new Context(r.g(),r.mc(),r.config(),r.widget(),r.state(),r.keys(),r.preview(),r.dt(),r.opacity()*fade);
            int w=cell(r.config())-2;
            c.panel(w,30);
            var expiry=r.config().awareness.effects;
            float targetGlow=expiry.enabled&&row.live&&!row.data.isInfiniteDuration()
                ? Math.clamp(1-row.data.getDuration()/(20f*expiry.seconds),0,1)*expiry.intensity:0;
            float glow=row.expiry.update(targetGlow,now,DesignTokens.BAR,r.animate());
            int hot=0xff000000|expiry.color;
            if(glow>.005f){
                c.g().fillGradient(3,2,w-3,16,c.color(ThemeManager.alpha(hot,.24f*glow)),c.color(ThemeManager.alpha(hot,0)));
                c.g().fill(4,1,w-4,2,c.color(ThemeManager.alpha(hot,.9f*glow)));
                c.g().fill(4,28,w-4,29,c.color(ThemeManager.alpha(hot,.52f*glow)));
            }
            c.g().blitSprite(RenderPipelines.GUI_TEXTURED,Gui.getMobEffectSprite(row.data.getEffect()),7,6,18,18,c.color(0xFFFFFFFF));
            Object language=net.minecraft.locale.Language.getInstance();int level=row.data.getAmplifier()+1;
            if(row.language!=language||row.lastLevel!=level){
                row.language=language;row.lastLevel=level;
                row.title=I18n.get(row.data.getDescriptionId())+" "+level;
            }
            int seconds=row.data.isInfiniteDuration()?-1:Math.max(0,row.data.getDuration()/20);
            if(row.lastSeconds!=seconds){
                row.lastSeconds=seconds;row.time=seconds<0?"∞":seconds/60+":"+(seconds%60<10?"0":"")+seconds%60;
            }
            if(r.config().effectNames){
                String title=r.mc().font.plainSubstrByWidth(row.title,126);
                if(!title.equals(row.title))title=title.substring(0,Math.max(0,title.length()-1))+"…";
                c.type(title,31,6,.83f,DesignTokens.TEXT);
                c.type(row.time,31,18,.78f,ThemeManager.mix(ThemeManager.color(Token.EFFECTS,0xFF000000|r.config().accent),hot,Math.min(1,glow*1.7f)));
            }else{
                c.type(Integer.toString(level),31,5,.8f,DesignTokens.SECONDARY);
                c.type(row.time,31,17,.85f,ThemeManager.mix(DesignTokens.TEXT,hot,Math.min(1,glow*1.7f)));
            }
            r.g().pose().popMatrix();
        }
    }
}
