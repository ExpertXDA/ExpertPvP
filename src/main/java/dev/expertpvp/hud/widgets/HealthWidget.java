package dev.expertpvp.hud.widgets;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.appearance.AppearanceState.Token;
import dev.expertpvp.awareness.NutritionHud;
import dev.expertpvp.visual.ThemeManager;
import dev.expertpvp.core.ClientState;
import dev.expertpvp.hud.HudElement;
import dev.expertpvp.visual.*;
import net.minecraft.resources.Identifier;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.util.Mth;
import java.util.Locale;

public final class HealthWidget implements HudElement {
    private static final Identifier FULL=Identifier.withDefaultNamespace("hud/heart/full"), HALF=Identifier.withDefaultNamespace("hud/heart/half"), EMPTY=Identifier.withDefaultNamespace("hud/heart/container");
    private final AnimationEngine.Channel healthBar=new AnimationEngine.Channel(),absBar=new AnimationEngine.Channel();
    private float lastHp=-1,lastMax=-1,lastAbs=-1;
    private String health="",maximum="",absorptionText="";
    public String id(){return "health";}
    public int width(ClientConfig c,ClientState s){return 156;}
    public int height(ClientConfig c,ClientState s){return switch(c.healthStyle){case HEARTS->68;case BAR->38;case NUMBER->40;case COMBINED->60;};}
    public void render(Context r){
        float hp=r.preview()&&!r.state().present?18:r.state().health;
        float max=Math.max(1,r.state().maxHealth),abs=r.state().absorption;
        if(hp!=lastHp||max!=lastMax||abs!=lastAbs){
            health=String.format(Locale.ROOT,"%.1f",hp);maximum=String.format(Locale.ROOT,"/ %.0f",max);
            absorptionText=String.format(Locale.ROOT,"+%.1f ABS",abs);lastHp=hp;lastMax=max;lastAbs=abs;
        }
        int h=height(r.config(),r.state());r.panel(156,h);
        float fill=healthBar.update(Math.clamp(hp/max,0,1),r.now(),DesignTokens.BAR,r.animate());
        float gain=r.preview()?0:NutritionHud.healthGain(r.mc().player,r.config());
        float forecast=gain>0?Math.clamp((hp+gain)/max,0,1):fill;
        int healthColor=ThemeManager.color(Token.HEALTH,0xff000000|r.config().secondaryAccent);
        var foodStyle=r.config().awareness.foodStyle;
        int forecastColor=foodStyle.healthPreview(healthColor);
        float shield=absBar.update(Math.clamp(abs/max,0,1),r.now(),DesignTokens.BAR,r.animate());
        if(r.config().healthStyle==ClientConfig.HealthStyle.BAR){
            r.type("HP",8,7,.78f,DesignTokens.SECONDARY);
            r.type(health+" "+maximum,55,7,.86f,DesignTokens.TEXT);
            bar(r,22,fill,forecast,healthColor,forecastColor);if(abs>0)bar(r,29,shield,shield,DesignTokens.ABSORPTION,0);return;
        }
        float metricScale=Math.min(1.65f,70f/Math.max(1,r.mc().font.width(health)));
        r.type(health,8,10,metricScale,DesignTokens.TEXT);
        r.type(maximum,11+r.mc().font.width(health)*metricScale,16,.85f,DesignTokens.SECONDARY);
        r.type("HP",135,10,.7f,ThemeManager.color(Token.HEALTH,0xFF000000|r.config().secondaryAccent));
        if(r.config().healthStyle==ClientConfig.HealthStyle.HEARTS){
            int count=Math.min(30,(int)Math.ceil(max/2));
            int current=Mth.ceil(hp),predicted=Mth.ceil(Math.min(max,hp+gain));
            for(int i=0;i<count;i++){
                int x=8+(i%15)*9,y=30+(i/15)*10,tint=r.color(0xFFFFFFFF);
                r.g().blitSprite(RenderPipelines.GUI_TEXTURED,EMPTY,x,y,9,9,tint);
                if(hp>i*2)r.g().blitSprite(RenderPipelines.GUI_TEXTURED,hp>=i*2+2?FULL:HALF,x,y,9,9,tint);
                NutritionHud.renderHeartPreview(r.g(),x,y,Math.clamp(current-i*2,0,2),Math.clamp(predicted-i*2,0,2),foodStyle,r.opacity());
            }
            if(abs>0)r.type(absorptionText,8,56,.78f,DesignTokens.ABSORPTION);
        }else if(r.config().healthStyle==ClientConfig.HealthStyle.COMBINED){
            bar(r,34,fill,forecast,healthColor,forecastColor);
            if(abs>0){bar(r,42,shield,shield,DesignTokens.ABSORPTION,0);r.type(absorptionText,8,49,.72f,DesignTokens.ABSORPTION);}
            else r.type("VITALS",8,47,.65f,DesignTokens.QUIET);
        }else{
            if(abs>0)r.type(absorptionText,8,gain>0?26:28,.78f,DesignTokens.ABSORPTION);
            if(gain>0)bar(r,34,fill,forecast,healthColor,forecastColor);
        }
    }
    private void bar(Context r,int y,float value,float forecast,int color,int forecastColor){
        GlassRenderer.rounded(r.g(),8,y,140,4,2,r.color(0xFF242A3A));
        int w=Math.round(140*value);
        int end=Math.round(140*forecast);
        if(end>w){
            r.g().enableScissor(8+w,y,8+end,y+4);
            try {
                GlassRenderer.rounded(r.g(),8,y,end,4,2,r.color(forecastColor));
            } finally {
                r.g().disableScissor();
            }
        }
        if(w>0)GlassRenderer.rounded(r.g(),8,y,w,4,2,r.color(color));
        if(w>3)r.g().fill(10,y,8+w-1,y+1,r.color(0x50FFFFFF));
    }
}
