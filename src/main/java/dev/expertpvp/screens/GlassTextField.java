package dev.expertpvp.screens;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.visual.*;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import java.util.function.Supplier;

public final class GlassTextField extends EditBox {
    private final Supplier<ClientConfig> config;
    private final Font font;
    public GlassTextField(Font font,int x,int y,int width,Component label,Supplier<ClientConfig> config){
        super(font,x+8,y,width-16,30,label);this.config=config;this.font=font;setBordered(false);setTextColor(DesignTokens.TEXT);setTextColorUneditable(DesignTokens.QUIET);
    }
    @Override public void renderWidget(GuiGraphics g,int mx,int my,float delta){
        var c=config.get();setTextColor(ThemeManager.textColor(DesignTokens.TEXT));setTextColorUneditable(ThemeManager.textColor(DesignTokens.QUIET));
        GlassRenderer.rounded(g,getX()-8,getY(),getWidth()+16,getHeight(),6,isFocused()?0x60344D62:0x30242D3F);
        GlassRenderer.rounded(g,getX()-7,getY()+1,getWidth()+14,getHeight()-2,5,ThemeManager.color(dev.expertpvp.appearance.AppearanceState.Token.SURFACE,0x400C111D));
        g.pose().pushMatrix();g.pose().translate(getX(),getY()+4);g.pose().scale(.66f,.66f);g.drawString(font,getMessage(),0,0,ThemeManager.textColor(DesignTokens.SECONDARY),false);g.pose().popMatrix();
        g.pose().pushMatrix();g.pose().translate(0,16);super.renderWidget(g,mx,my,delta);g.pose().popMatrix();
        String value=getValue();if(value.matches("#[0-9a-fA-F]{6}"))GlassRenderer.rounded(g,getX()+getWidth()-15,getY()+10,12,12,4,0xFF000000|Integer.parseInt(value.substring(1),16));
    }
}
