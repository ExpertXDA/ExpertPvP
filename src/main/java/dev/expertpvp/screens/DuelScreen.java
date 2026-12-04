package dev.expertpvp.screens;

import dev.expertpvp.visual.ThemeManager;

import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.visual.*;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.*;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import java.util.*;
import java.util.function.*;

abstract class DuelScreen extends Screen {
    protected final ExpertPvPClient app;
    protected final Screen parent;
    protected String status="";
    protected final List<AbstractWidget> form=new ArrayList<>();
    protected int formX=12,formWidth,formScroll,formTop=64;
    protected DuelScreen(Screen parent,ExpertPvPClient app,String title){super(Component.translatable("expertpvp."+title));this.parent=parent;this.app=app;}
    protected static String tr(String key,Object...args){
        if(key.equals("duel.error")&&args.length==1){
            String errorKey="expertpvp.duel.error."+args[0],value=I18n.get(errorKey);
            if(!value.equals(errorKey))return value;
        }
        return I18n.get("expertpvp."+key,args);
    }
    protected static String label(String group,Enum<?> value){return tr("duel."+group+"."+value.name().toLowerCase(Locale.ROOT));}
    protected GlassButton button(int x,int y,int w,int h,String label,Runnable action){
        return addRenderableWidget(new GlassButton(x,y,Math.max(24,w),h,Component.literal(label),action,app.config()::get));
    }
    protected <W extends AbstractWidget> W row(W widget){form.add(widget);addRenderableWidget(widget);return widget;}
    protected void action(String text,Runnable action){row(new GlassButton(formX,0,formWidth,26,Component.literal(text),action,app.config()::get));}
    protected void info(String text){var b=new GlassButton(formX,0,formWidth,26,Component.literal(text),()->{},app.config()::get);b.active=false;row(b);}
    protected EditBox field(String title,String value,int max,Consumer<String> changed){
        var field=new GlassTextField(font,formX,0,formWidth,Component.literal(title),app.config()::get);
        field.setMaxLength(max);field.setValue(value);field.setResponder(changed);return row(field);
    }
    protected void toggle(String title,BooleanSupplier value,Consumer<Boolean> changed){row(new GlassToggle(formX,0,formWidth,title,value,changed,app.config()::get));}
    protected <E extends Enum<E>> void choice(String title,E current,E[] values,Consumer<E> changed,String group){
        row(new GlassDropdown<>(formX,0,formWidth,title,current,values,changed,v->label(group,v),app.config()::get));
    }
    protected void slider(String title,double value,double min,double max,double step,DoubleConsumer changed){
        row(new GlassSlider(formX,0,formWidth,title,value,min,max,step,changed,app.config()::get));
    }
    protected void positionForm(){
        int total=form.stream().mapToInt(w->w.getHeight()+6).sum();
        formScroll=Math.clamp(formScroll,0,Math.max(0,total-(height-formTop-48)));
        int y=formTop-formScroll;
        for(var w:form){w.setY(y);w.visible=y>=formTop&&y+w.getHeight()<=height-45;y+=w.getHeight()+6;}
    }
    protected void footer(){
        button(12,height-32,Math.min(100,width/3),22,tr("back"),this::onClose);
    }
    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical){
        for(var w:form)if(w instanceof GlassDropdown<?> d&&d.isOpen())return d.mouseScrolled(x,y,horizontal,vertical);
        formScroll-=(int)(vertical*38);positionForm();return true;
    }
    protected void backdrop(GuiGraphics g,String subtitle){
        var c=app.config().get();g.fillGradient(0,0,width,height,ThemeManager.color(dev.expertpvp.appearance.AppearanceState.Token.BACKGROUND,0xD50A1020),ThemeManager.color(dev.expertpvp.appearance.AppearanceState.Token.BACKGROUND,0xE00C1422));
        GlassRenderer.panel(g,5,5,width-10,height-10,c.theme,1,c.accent,c.secondaryAccent,c.shadows);
        BrandMark.draw(g,10,7,30,1);g.drawString(font,title,46,13,ThemeManager.textColor(DesignTokens.TEXT),false);
        small(g,subtitle,46,29,width-58,ThemeManager.textColor(DesignTokens.SECONDARY),.74f);
        g.fill(12,48,width-12,49,0x402E7895);
    }
    protected void small(GuiGraphics g,String text,int x,int y,int width,int color,float scale){
        g.pose().pushMatrix();g.pose().translate(x,y);g.pose().scale(scale,scale);
        g.drawString(font,font.plainSubstrByWidth(text,Math.max(1,(int)(width/scale))),0,0,ThemeManager.textColor(color),false);g.pose().popMatrix();
    }
    protected void popups(GuiGraphics g,int mx,int my){for(var w:form)if(w.visible&&w instanceof GlassDropdown<?> d)d.renderPopup(g,mx,my);}
    protected void controls(GuiGraphics g,int mx,int my,float delta){super.render(g,mx,my,delta);}
    @Override public void render(GuiGraphics g,int mx,int my,float delta){
        try(var appearance=ThemeManager.scope(app.config().get(),"duel_studio",null)){
        backdrop(g,"");controls(g,mx,my,delta);popups(g,mx,my);
        if(!status.isBlank())small(g,status,12,height-44,width-24,0xFFFFC5DA,.8f);

        }
    }
    @Override public void onClose(){minecraft.setScreen(parent);}
    @Override public boolean isPauseScreen(){return false;}
}
