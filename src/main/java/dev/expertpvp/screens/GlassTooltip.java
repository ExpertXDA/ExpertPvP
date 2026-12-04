package dev.expertpvp.screens;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.visual.*;
import net.minecraft.client.gui.*;
import net.minecraft.network.chat.Component;

public final class GlassTooltip {
    private String text="";
    private long since;
    private final AnimationEngine.Channel fade=new AnimationEngine.Channel();
    public GlassTooltip(){fade.reset(0);}
    public void render(GuiGraphics g,Font font,String hovered,int mx,int my,ClientConfig c){
        long now=System.nanoTime();
        if(hovered!=null&&!hovered.equals(text)){text=hovered;since=now;fade.reset(0);}
        boolean show=hovered!=null&&now-since>350_000_000L;
        float a=fade.update(show?1:0,now,DesignTokens.TOOLTIP,ThemeManager.animate(c));
        if(a<.01||text.isEmpty())return;
        int w=Math.min(g.guiWidth()-24,Math.min(240,font.width(text)+16));
        var lines=font.split(Component.literal(text),w-16);int h=lines.size()*10+14;
        int x=Math.clamp(mx+10,6,g.guiWidth()-w-6),y=Math.clamp(my+14,6,Math.max(6,g.guiHeight()-h-6));
        g.nextStratum();GlassRenderer.panel(g,x,y,w,h,c.theme,a,c.accent,c.secondaryAccent,c.shadows);
        for(int i=0;i<lines.size();i++)g.drawString(font,lines.get(i),x+8,y+7+i*10,ThemeManager.alpha(ThemeManager.textColor(DesignTokens.TEXT),a),false);
    }
}
