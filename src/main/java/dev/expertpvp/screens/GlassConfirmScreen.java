package dev.expertpvp.screens;

import dev.expertpvp.visual.ThemeManager;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.visual.*;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import java.util.function.Supplier;

public final class GlassConfirmScreen extends Screen {
    private final Screen parent;
    private final Runnable confirmed;
    private final Supplier<ClientConfig> config;
    public GlassConfirmScreen(Screen parent,Component title,Runnable confirmed,Supplier<ClientConfig> config){super(title);this.parent=parent;this.confirmed=confirmed;this.config=config;}
    private int panelHeight(int width){return Math.max(108,70+font.split(title,width-58).size()*font.lineHeight);}
    private int panelY(int panelHeight){return height/2-panelHeight/2+6;}
    @Override protected void init(){
        int w=Math.min(width-32,290),x=(width-w)/2,h=panelHeight(w),y=panelY(h)+h-60;
        addRenderableWidget(new GlassButton(x+12,y+18,w/2-18,24,Component.translatable("expertpvp.confirm"),()->{minecraft.setScreen(parent);confirmed.run();},config));
        addRenderableWidget(new GlassButton(x+w/2+6,y+18,w/2-18,24,Component.translatable("expertpvp.cancel"),this::onClose,config));
    }
    @Override public void render(GuiGraphics g,int mx,int my,float delta){
        try(var appearance=ThemeManager.scope(config.get(),"settings",null)){
        g.fill(0,0,width,height,0xF0080C14);int w=Math.min(width-32,290),x=(width-w)/2,h=panelHeight(w),y=panelY(h);var c=config.get();
        GlassRenderer.panel(g,x,y,w,h,c.theme,1,c.accent,c.secondaryAccent,c.shadows);
        BrandMark.draw(g,x+9,y+11,29,1);
        g.drawWordWrap(font,title,x+45,y+16,w-58,ThemeManager.textColor(DesignTokens.TEXT));super.render(g,mx,my,delta);

        }
    }
    @Override public void onClose(){minecraft.setScreen(parent);}
    @Override public boolean isPauseScreen(){return false;}
}
