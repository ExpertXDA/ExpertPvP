package dev.expertpvp.screens;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.visual.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.network.chat.Component;
import java.util.function.Supplier;

public class GlassButton extends Button {
    protected final Supplier<ClientConfig> config;
    private final AnimationEngine.Channel hover=new AnimationEngine.Channel(),press=new AnimationEngine.Channel();
    private long pressedUntil;
    public GlassButton(int x,int y,int w,int h,Component message,Runnable action,Supplier<ClientConfig> config){super(x,y,w,h,message,b->action.run(),DEFAULT_NARRATION);this.config=config;}
    @Override public void onClick(MouseButtonEvent event,boolean twice){pressedUntil=System.nanoTime()+90_000_000L;super.onClick(event,twice);}
    @Override public void onPress(InputWithModifiers input){pressedUntil=System.nanoTime()+90_000_000L;super.onPress(input);}
    @Override protected void renderContents(GuiGraphics g,int mx,int my,float delta){
        var c=config.get();long now=System.nanoTime();boolean animate=ThemeManager.animate(c);
        float over=hover.update(isHoveredOrFocused()&&active?1:0,now,DesignTokens.HOVER,animate);
        float down=press.update(now<pressedUntil?1:0,now,DesignTokens.PRESS,animate);
        float scale=1-down*.025f*c.effectIntensity;
        g.pose().pushMatrix();g.pose().translate(getX()+width/2f,getY()+height/2f);g.pose().scale(scale,scale);g.pose().translate(-width/2f,-height/2f);
        GlassRenderer.rounded(g,0,0,width,height,6,ThemeManager.alpha(ThemeManager.color(dev.expertpvp.appearance.AppearanceState.Token.BORDER,active?0x343C536C:0x1830394A),alpha));
        GlassRenderer.rounded(g,1,1,width-2,height-2,5,ThemeManager.alpha(ThemeManager.color(dev.expertpvp.appearance.AppearanceState.Token.SURFACE,0x23101929),alpha));
        GlassRenderer.rounded(g,1,1,width-2,height-2,5,ThemeManager.alpha(ThemeManager.color(dev.expertpvp.appearance.AppearanceState.Token.ACCENT1,0x45000000|c.accent),over*alpha*.45f));
        if(over>.01)g.fill(6,height-1,width-6,height,ThemeManager.alpha(ThemeManager.color(dev.expertpvp.appearance.AppearanceState.Token.ACCENT1,0xFF000000|c.accent),over*alpha*.8f));
        var font=Minecraft.getInstance().font;
        String label=font.plainSubstrByWidth(getMessage().getString(),(int)((width-16)/.9f));
        g.pose().translate(8,(height-8*.9f)/2);g.pose().scale(.9f,.9f);
        g.drawString(font,label,0,0,ThemeManager.alpha(ThemeManager.textColor(active?DesignTokens.TEXT:DesignTokens.QUIET),alpha),false);
        g.pose().popMatrix();
    }
}
