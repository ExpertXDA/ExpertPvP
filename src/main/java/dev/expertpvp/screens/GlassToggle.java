package dev.expertpvp.screens;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.visual.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import java.util.function.*;

public final class GlassToggle extends Button {
    private final Supplier<ClientConfig> config;
    private final BooleanSupplier getter;
    private final String label;
    private final AnimationEngine.Channel motion=new AnimationEngine.Channel();
    private final AnimationEngine.Channel hover=new AnimationEngine.Channel();
    public GlassToggle(int x,int y,int w,String label,BooleanSupplier getter,Consumer<Boolean> setter,Supplier<ClientConfig> config){
        super(x,y,w,26,Component.empty(),b->{setter.accept(!getter.getAsBoolean());b.setMessage(message(label,getter));},DEFAULT_NARRATION);
        this.label=label;this.getter=getter;this.config=config;setMessage(message(label,getter));
        motion.reset(getter.getAsBoolean()?1:0);
    }
    private static Component message(String label,BooleanSupplier getter){return Component.literal(label+": "+I18n.get(getter.getAsBoolean()?"expertpvp.on":"expertpvp.off"));}
    @Override protected void renderContents(GuiGraphics g,int mx,int my,float delta){
        var c=config.get();float t=motion.update(getter.getAsBoolean()?1:0,System.nanoTime(),DesignTokens.RELEASE,ThemeManager.animate(c));
        float over=hover.update(isHoveredOrFocused()?1:0,System.nanoTime(),DesignTokens.HOVER,ThemeManager.animate(c));
        SmoothShape.draw(g,getX(),getY(),width,height,7,ThemeManager.alpha(ThemeManager.color(dev.expertpvp.appearance.AppearanceState.Token.SURFACE,0x243B4C62),alpha),ThemeManager.alpha(ThemeManager.color(dev.expertpvp.appearance.AppearanceState.Token.SURFACE,0x200B1422),alpha));
        if(over>.01f)SmoothShape.draw(g,getX(),getY(),width,height,7,ThemeManager.alpha(0x12000000|c.accent,alpha*over),ThemeManager.alpha(0x09000000|c.accent,alpha*over));
        var font=Minecraft.getInstance().font;
        g.pose().pushMatrix();g.pose().translate(getX()+8,getY()+9);g.pose().scale(.9f,.9f);
        g.drawString(font,font.plainSubstrByWidth(label,(int)((width-50)/.9f)),0,0,ThemeManager.alpha(ThemeManager.textColor(DesignTokens.TEXT),alpha),false);g.pose().popMatrix();
        int x=getX()+width-39,y=getY()+5;
        SmoothShape.draw(g,x,y,30,16,8,ThemeManager.alpha(ThemeManager.mix(0x80556A83,0xC88DE2FF,t),alpha),ThemeManager.alpha(ThemeManager.mix(0x40314259,0x8052AACA,t),alpha));
        SmoothShape.draw(g,x+1,y+1,28,14,7,ThemeManager.alpha(ThemeManager.mix(0xFF1D2A3B,0xFF247E9E,t),alpha),ThemeManager.alpha(ThemeManager.mix(0xFF172332,0xFF17536E,t),alpha));
        float knob=x+3+t*14;
        SmoothShape.draw(g,knob-.5f,y+3,11,11,5,ThemeManager.alpha(0x50040D19,alpha),ThemeManager.alpha(0x60040D19,alpha));
        SmoothShape.draw(g,knob,y+2.5f,11,11,5,ThemeManager.alpha(ThemeManager.mix(0xFF97AAC0,0xFFF2FCFF,t),alpha),ThemeManager.alpha(ThemeManager.mix(0xFF6D8199,0xFFB8DFED,t),alpha));
    }
}
