package dev.expertpvp.screens;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.visual.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.input.*;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import java.util.function.*;

public final class GlassDropdown<E> extends GlassButton {
    private final String label;
    private final E[] options;
    private final Consumer<E> setter;
    private final Function<E,String> text;
    private E selected;
    private boolean open;
    private int first;
    private int highlighted;
    private String context="";
    private final AnimationEngine.Channel fade=new AnimationEngine.Channel();
    public GlassDropdown(int x,int y,int width,String label,E selected,E[] options,Consumer<E> setter,Function<E,String> text,Supplier<ClientConfig> config){
        super(x,y,width,26,Component.literal(label.isBlank()?text.apply(selected):label+": "+text.apply(selected)),()->{},config);
        this.label=label;this.selected=selected;this.options=options;this.setter=setter;this.text=text;fade.reset(0);
    }
    private int count(){return Math.min(8,options.length);}
    private int popupY(){int h=count()*20+8;int sh=Minecraft.getInstance().getWindow().getGuiScaledHeight();return getY()+height+h<sh-8?getY()+height+3:Math.max(8,getY()-h-3);}
    public boolean isOpen(){return open;}
    public String context(){return context;}
    public void context(String value){context=value;setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(value)));}
    @Override public net.minecraft.network.chat.MutableComponent createNarrationMessage(){
        return context.isBlank()?super.createNarrationMessage():Component.literal(context).append(": ").append(super.createNarrationMessage());
    }
    private String caption(E option){return label.isBlank()?text.apply(option):label+": "+text.apply(option);}
    @Override public void onPress(InputWithModifiers input){open=!open;highlighted=Math.max(0,java.util.Arrays.asList(options).indexOf(selected));}
    @Override public boolean mouseClicked(MouseButtonEvent event,boolean twice){
        if(open){
            int y=popupY();
            if(event.x()>=getX()&&event.x()<getX()+width&&event.y()>=y+4&&event.y()<y+4+count()*20){
                int index=Math.clamp(first+(int)((event.y()-y-4)/20),0,options.length-1);
                selected=options[index];setter.accept(selected);setMessage(Component.literal(caption(selected)));open=false;return true;
            }
            if(!isMouseOver(event.x(),event.y()))open=false;
        }
        return super.mouseClicked(event,twice);
    }
    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical){if(!open)return false;first=Math.clamp(first-(int)vertical,0,Math.max(0,options.length-count()));return true;}
    @Override public boolean keyPressed(KeyEvent event){
        if(open){
            if(event.key()==GLFW.GLFW_KEY_ESCAPE){open=false;return true;}
            if(event.key()==GLFW.GLFW_KEY_UP||event.key()==GLFW.GLFW_KEY_DOWN){
                highlighted=Math.clamp(highlighted+(event.key()==GLFW.GLFW_KEY_UP?-1:1),0,options.length-1);
                first=Math.clamp(first,Math.max(0,highlighted-count()+1),highlighted);return true;
            }
            if(event.key()==GLFW.GLFW_KEY_ENTER||event.key()==GLFW.GLFW_KEY_KP_ENTER||event.key()==GLFW.GLFW_KEY_SPACE){
                selected=options[highlighted];setter.accept(selected);setMessage(Component.literal(caption(selected)));open=false;return true;
            }
        }
        return super.keyPressed(event);
    }
    public void renderPopup(GuiGraphics g,int mx,int my){
        var c=config.get();float a=fade.update(open?1:0,System.nanoTime(),DesignTokens.PANEL,ThemeManager.animate(c));
        if(a<.01)return;int y=popupY();g.nextStratum();
        GlassRenderer.panel(g,getX(),y,width,count()*20+8,c.theme,a,c.accent,c.secondaryAccent,c.shadows);
        var font=Minecraft.getInstance().font;
        for(int i=0;i<count();i++){
            int row=y+4+i*20;E option=options[first+i];
            if(option.equals(selected)||open&&first+i==highlighted||(mx>=getX()&&mx<getX()+width&&my>=row&&my<row+20))GlassRenderer.rounded(g,getX()+3,row,width-6,19,3,ThemeManager.alpha(0x55000000|c.accent,a));
            g.drawString(font,text.apply(option),getX()+9,row+6,ThemeManager.alpha(ThemeManager.textColor(DesignTokens.TEXT),a),false);
        }
    }
}
