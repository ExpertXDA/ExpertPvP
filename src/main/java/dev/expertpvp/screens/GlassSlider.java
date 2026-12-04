package dev.expertpvp.screens;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.visual.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.network.chat.Component;
import java.util.Locale;
import java.util.function.*;

public final class GlassSlider extends AbstractSliderButton {
    private final String label;
    private final double min,max,step;
    private final DoubleConsumer setter;
    private final Supplier<ClientConfig> config;
    private final AnimationEngine.Channel track=new AnimationEngine.Channel(),hover=new AnimationEngine.Channel();
    private String number;
    public GlassSlider(int x,int y,int w,String label,double initial,double min,double max,double step,DoubleConsumer setter,Supplier<ClientConfig> config){
        super(x,y,w,30,Component.empty(),(initial-min)/(max-min));this.label=label;this.min=min;this.max=max;this.step=step;this.setter=setter;this.config=config;track.reset((float)value);updateMessage();
    }
    private double actual(){return Math.clamp(Math.round((min+value*(max-min))/step)*step,min,max);}
    @Override protected void updateMessage(){number=String.format(Locale.ROOT,step>=1?"%.0f":"%.2f",actual());setMessage(Component.literal(label+": "+number));}
    @Override protected void applyValue(){setter.accept(actual());}
    @Override public void renderWidget(GuiGraphics g,int mx,int my,float delta){
        var c=config.get();boolean animate=ThemeManager.animate(c);long now=System.nanoTime();
        float pos=track.update((float)value,now,.09,animate),over=hover.update(isHoveredOrFocused()?1:0,now,DesignTokens.HOVER,animate);
        SmoothShape.draw(g,getX(),getY(),width,height,7,ThemeManager.alpha(ThemeManager.color(dev.expertpvp.appearance.AppearanceState.Token.SURFACE,0x243B4C62),alpha),ThemeManager.alpha(ThemeManager.color(dev.expertpvp.appearance.AppearanceState.Token.SURFACE,0x200B1422),alpha));
        var font=Minecraft.getInstance().font;
        g.pose().pushMatrix();g.pose().translate(getX()+8,getY()+6);g.pose().scale(.82f,.82f);
        g.drawString(font,font.plainSubstrByWidth(label,(int)((width-55)/.82f)),0,0,ThemeManager.alpha(ThemeManager.textColor(DesignTokens.SECONDARY),alpha),false);g.pose().popMatrix();
        g.drawString(font,number,getX()+width-font.width(number)-8,getY()+5,ThemeManager.alpha(ThemeManager.textColor(DesignTokens.TEXT),alpha),false);
        int x=getX()+8,y=getY()+22,w=width-16;
        SmoothShape.draw(g,x,y,w,3,1,ThemeManager.alpha(0xFF354C62,alpha),ThemeManager.alpha(0xFF22364B,alpha));
        SmoothShape.draw(g,x,y,Math.max(2,Math.round(w*pos)),3,1,ThemeManager.alpha(ThemeManager.color(dev.expertpvp.appearance.AppearanceState.Token.ACCENT1,0xFF000000|c.accent),alpha),ThemeManager.alpha(ThemeManager.color(dev.expertpvp.appearance.AppearanceState.Token.ACCENT1,0xFF000000|c.accent),alpha));
        int knob=x+Math.round(w*pos);
        if(over>.01&&c.effectIntensity>0)SmoothShape.draw(g,knob-6,y-5,12,12,6,ThemeManager.alpha(0x35000000|c.accent,alpha*over*c.effectIntensity),ThemeManager.alpha(0x18000000|c.accent,alpha*over*c.effectIntensity));
        SmoothShape.draw(g,knob-4,y-2.5f,8,8,4,ThemeManager.alpha(0xFFF2FCFF,alpha),ThemeManager.alpha(0xFFADD4E5,alpha));
    }
}
