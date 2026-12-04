package dev.expertpvp.screens;

import dev.expertpvp.visual.ThemeManager;

import dev.expertpvp.config.*;
import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.hud.*;
import dev.expertpvp.visual.*;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.*;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import java.util.*;
import java.util.function.Consumer;

public final class HudEditorScreen extends Screen {
    private final ExpertPvPClient app;
    private final Screen parent;
    private final Consumer<ClientConfig> apply;
    private final EditHistory history=new EditHistory();
    private ClientConfig draft;
    private String selected="keystrokes", beforeDrag;
    private boolean dragging,resizing;
    private double offsetX,offsetY;
    private float dragStartScale,dragStartWidth;
    private int panelX,scroll;
    private final List<AbstractWidget> controls=new ArrayList<>();
    private boolean chromeVisible=true;
    private GlassButton chromeToggle;
    private final GlassTooltip tooltip=new GlassTooltip();
    private final Map<String,AnimationEngine.Channel> selections=new HashMap<>();
    private final AnimationEngine.Channel guidesMotion=new AnimationEngine.Channel(),snapMotion=new AnimationEngine.Channel();
    private long inspectorOpened=System.nanoTime();

    public HudEditorScreen(Screen parent,ExpertPvPClient app,ClientConfig initial,Consumer<ClientConfig> apply) {
        super(Component.translatable("expertpvp.editor")); this.parent=parent;this.app=app;this.apply=apply;
        this.draft=ConfigManager.copy(initial);
        for(String id:ClientConfig.WIDGETS){var motion=new AnimationEngine.Channel();motion.reset(0);selections.put(id,motion);}snapMotion.reset(0);
    }
    public ClientConfig draft(){return draft;}
    public String selected(){return selected;}
    private String tr(String key){return I18n.get("expertpvp."+key);}
    private String value(Enum<?> v){return tr("value."+v.name().toLowerCase(Locale.ROOT));}
    private GlassButton button(int x,int y,int w,int h,String label,Runnable action) {
        return addRenderableWidget(new GlassButton(x,y,w,h,Component.literal(label),action,()->draft));
    }
    @Override protected void init() {
        controls.clear();panelX=width-Math.min(174,width/2);
        int toggleWidth=Math.min(130,width/3);
        toggleWidth=Math.min(toggleWidth,Math.max(75,width-214));
        chromeToggle=button(chromeVisible?36:(width-toggleWidth)/2,8,toggleWidth,24,tr(chromeVisible?"editor.panels.hide":"editor.panels.show"),()->{chromeVisible=!chromeVisible;rebuildWidgets();});
        button(width-164,8,74,24,tr("undo"),()->{draft=history.undo(draft);rebuildWidgets();});
        button(width-86,8,78,24,tr("redo"),()->{draft=history.redo(draft);rebuildWidgets();});
        int bw=(width-40)/5;
        button(8,height-30,bw,22,tr("apply"),()->{apply.accept(ConfigManager.copy(draft));minecraft.setScreen(parent);});
        button(14+bw,height-30,bw,22,tr("cancel"),this::onClose);
        button(20+2*bw,height-30,bw,22,tr("reset"),()->minecraft.setScreen(new GlassConfirmScreen(this,Component.translatable("expertpvp.reset.confirm"),()->change(()->draft.widgets=ClientConfig.defaults()),()->draft)));
        button(26+3*bw,height-30,bw,22,tr("settings"),()->minecraft.setScreen(new SettingsScreen(this,app,draft,c->{history.record(draft);draft=ConfigManager.copy(c);rebuildWidgets();})));
        button(32+4*bw,height-30,bw,22,tr("widget.next"),()->{
            selected=ClientConfig.WIDGETS[(Arrays.asList(ClientConfig.WIDGETS).indexOf(selected)+1)%ClientConfig.WIDGETS.length];rebuildWidgets();
            inspectorOpened=System.nanoTime();
        });
        var w=draft.widgets.get(selected);
        control(tr("widget."+selected),()->{}).active=false;
        control(tr("enabled")+": "+tr(w.enabled?"on":"off"),()->change(()->w.enabled=!w.enabled));
        slider("scale",w.scale,.5,3,.05,v->{history.record(draft);w.scale=(float)v;});
        slider("opacity",w.opacity,.1,1,.05,v->{history.record(draft);w.opacity=(float)v;});
        control(tr("anchor")+": "+value(w.anchor),()->change(()->{
            var b=bounds(selected);w.anchor=ClientConfig.Anchor.values()[(w.anchor.ordinal()+1)%ClientConfig.Anchor.values().length];
            HudLayout.place(w,b.x(),b.y(),width,height,b.width(),b.height());
        }));
        control(tr("layer")+": "+w.layer+" ↑",()->change(()->w.layer=Math.min(100,w.layer+1)));
        control(tr("layer")+": "+w.layer+" ↓",()->change(()->w.layer=Math.max(-100,w.layer-1)));
        control(tr("visibility")+": "+value(w.visibility),()->change(()->w.visibility=ClientConfig.Visibility.values()[(w.visibility.ordinal()+1)%3]));
        control(tr("theme")+": "+(w.theme==null?tr("inherit"):value(w.theme)),()->change(()->w.theme=w.theme==null?ClientConfig.Theme.EXPERT_GLASS:w.theme==ClientConfig.Theme.CLASSIC?null:ClientConfig.Theme.values()[w.theme.ordinal()+1]));
        control(tr("reset.selected"),()->change(()->draft.widgets.put(selected,ClientConfig.defaults().get(selected))));
        control(tr("snap")+": "+tr(draft.snapToGrid?"on":"off"),()->change(()->draft.snapToGrid=!draft.snapToGrid));
        control(tr("guides")+": "+tr(draft.guides?"on":"off"),()->change(()->draft.guides=!draft.guides));
        control(tr("safe_zones")+": "+tr(draft.safeZones?"on":"off"),()->change(()->draft.safeZones=!draft.safeZones));
        control(tr("avoid_overlap")+": "+tr(draft.avoidOverlap?"on":"off"),()->change(()->draft.avoidOverlap=!draft.avoidOverlap));
        slider("grid",draft.grid,2,32,1,v->{history.record(draft);draft.grid=(int)v;});
        control(tr("animations")+": "+tr(draft.animations?"on":"off"),()->change(()->draft.animations=!draft.animations));
        positionControls();
    }
    private GlassButton control(String text,Runnable action){var b=new GlassButton(panelX+6,0,width-panelX-12,22,Component.literal(text),action,()->draft);controls.add(b);return addRenderableWidget(b);}
    private void slider(String key,double val,double min,double max,double step,java.util.function.DoubleConsumer setter){
        var b=new GlassSlider(panelX+6,0,width-panelX-12,tr(key),val,min,max,step,setter,()->draft);controls.add(b);addRenderableWidget(b);
    }
    private void change(Runnable action){history.record(draft);action.run();draft.validate();rebuildWidgets();}
    private void positionControls(){
        int total=0;for(var w:controls)total+=w.getHeight()+5;
        scroll=Math.clamp(scroll,0,Math.max(0,total-(height-96)));int y=46-scroll;
        for(var w:controls){w.setY(y);w.visible=y>=45&&y+w.getHeight()<=height-44;y+=w.getHeight()+5;}
    }
    private HudLayout.Bounds bounds(String id){return app.hud().bounds(app.hud().registry.get(id),draft,app.state(),width,height);}

    @Override public boolean mouseClicked(MouseButtonEvent event,boolean doubleClick){
        if(chromeVisible&&super.mouseClicked(event,doubleClick))return true;
        if(!chromeVisible&&chromeToggle.mouseClicked(event,doubleClick))return true;
        if(event.button()!=0||(chromeVisible&&(event.x()>=panelX||event.y()<38||event.y()>height-36)))return false;
        var list=app.hud().ordered(draft);
        for(int i=list.size()-1;i>=0;i--){
            String id=list.get(i).id();var b=bounds(id);
            if(!b.contains(event.x(),event.y()))continue;
            selected=id;dragging=true;inspectorOpened=System.nanoTime();
            resizing=event.x()>=b.x()+b.width()-7&&event.y()>=b.y()+b.height()-7;
            beforeDrag=ConfigManager.JSON.toJson(draft);
            offsetX=event.x()-b.x();offsetY=event.y()-b.y();
            dragStartScale=draft.widgets.get(id).scale;dragStartWidth=b.width();
            rebuildWidgets();return true;
        }
        return false;
    }
    @Override public boolean mouseDragged(MouseButtonEvent event,double dx,double dy){
        if(!dragging)return super.mouseDragged(event,dx,dy);
        var w=draft.widgets.get(selected);var b=bounds(selected);
        if(resizing){
            w.scale=Math.clamp(dragStartScale*(float)((event.x()-b.x())/Math.max(1,dragStartWidth)),.5f,3f);
            var resized=bounds(selected);
            HudLayout.place(w,b.x(),b.y(),width,height,resized.width(),resized.height());
        }else{
            float x=(float)(event.x()-offsetX),y=(float)(event.y()-offsetY);
            if(draft.snapToGrid){x=Math.round(x/draft.grid)*draft.grid;y=Math.round(y/draft.grid)*draft.grid;}
            if(draft.guides){
                float[] sx={0,(width-b.width())/2,width-b.width()};
                float[] sy={0,(height-b.height())/2,height-b.height()};
                for(float v:sx)if(Math.abs(x-v)<4)x=v;
                for(float v:sy)if(Math.abs(y-v)<4)y=v;
                for(var e:app.hud().registry.all())if(!e.id().equals(selected)){
                    var other=bounds(e.id());
                    if(Math.abs(x-other.x())<4)x=other.x();
                    if(Math.abs(y-other.y())<4)y=other.y();
                }
            }
            HudLayout.place(w,x,y,width,height,b.width(),b.height());
        }
        return true;
    }
    @Override public boolean mouseReleased(MouseButtonEvent event){
        if(dragging){dragging=false;resizing=false;
            snapMotion.reset(1);
            if(beforeDrag!=null&&!beforeDrag.equals(ConfigManager.JSON.toJson(draft)))history.recordJson(beforeDrag);
            beforeDrag=null;rebuildWidgets();return true;}
        return super.mouseReleased(event);
    }
    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical){
        if(chromeVisible&&x>=panelX){scroll-=(int)(vertical*40);positionControls();return true;}
        history.record(draft);var w=draft.widgets.get(selected);
        if(minecraft.hasAltDown())w.opacity=Math.clamp(w.opacity+(float)vertical*.05f,.1f,1f);
        else w.scale=Math.clamp(w.scale+(float)vertical*.05f,.5f,3f);
        rebuildWidgets();return true;
    }
    @Override public boolean keyPressed(KeyEvent event){
        if(event.key()==GLFW.GLFW_KEY_TAB){chromeVisible=!chromeVisible;rebuildWidgets();return true;}
        if(event.hasControlDown()&&event.key()==GLFW.GLFW_KEY_Z){draft=event.hasShiftDown()?history.redo(draft):history.undo(draft);rebuildWidgets();return true;}
        if(event.hasControlDown()&&event.key()==GLFW.GLFW_KEY_Y){draft=history.redo(draft);rebuildWidgets();return true;}
        if(event.key()==GLFW.GLFW_KEY_DELETE){change(()->draft.widgets.get(selected).enabled=false);return true;}
        if(event.key()>=GLFW.GLFW_KEY_RIGHT&&event.key()<=GLFW.GLFW_KEY_UP){
            history.record(draft);var w=draft.widgets.get(selected);var b=bounds(selected);
            float step=event.hasShiftDown()?draft.grid:1;
            float x=b.x()+(event.isRight()?step:event.isLeft()?-step:0);
            float y=b.y()+(event.key()==GLFW.GLFW_KEY_DOWN?step:event.key()==GLFW.GLFW_KEY_UP?-step:0);
            HudLayout.place(w,x,y,width,height,b.width(),b.height());return true;
        }
        return super.keyPressed(event);
    }
    @Override public void render(GuiGraphics g,int mx,int my,float delta){
        try(var appearance=ThemeManager.scope(draft,"hud_editor",null)){
        long now=System.nanoTime();boolean animate=ThemeManager.animate(draft);
        float guide=guidesMotion.update(dragging?1:.3f,now,DesignTokens.HOVER,animate);
        float snap=snapMotion.update(0,now,DesignTokens.PANEL,animate);
        g.fill(0,0,width,height,ThemeManager.color(dev.expertpvp.appearance.AppearanceState.Token.BACKGROUND,app.state().present?0x70080910:0xFF10101C));
        int canvasWidth=chromeVisible?panelX:width;
        if(draft.snapToGrid){
            for(int x=0;x<canvasWidth;x+=draft.grid)g.vLine(x,chromeVisible?37:0,chromeVisible?height-36:height,0x102AAFD8);
            for(int y=chromeVisible?38:0;y<(chromeVisible?height-36:height);y+=draft.grid)g.hLine(0,canvasWidth,y,0x102AAFD8);
        }
        if(draft.guides){g.vLine(width/2,37,height-36,ThemeManager.alpha(0x9971D9FF,guide));g.hLine(0,canvasWidth,height/2,ThemeManager.alpha(0x99ED93DF,guide));}
        app.hud().render(g,minecraft,draft,app.state(),app.keys(),true);
        if(draft.safeZones&&draft.guides)for(var zone:app.hud().safeZones()){
            g.renderOutline((int)zone.x(),(int)zone.y(),(int)zone.width(),(int)zone.height(),0x3077C8D8);
        }
        g.nextStratum();
        for(var e:app.hud().registry.all()){
            var b=bounds(e.id());boolean active=e.id().equals(selected);
            float selectedAlpha=selections.get(e.id()).update(active?1:0,now,DesignTokens.HOVER,animate);
            g.renderOutline((int)b.x()-1,(int)b.y()-1,(int)b.width()+2,(int)b.height()+2,ThemeManager.mix(0x225B5571,0xFF71D9FF,selectedAlpha));
            if(active&&snap>.01)g.renderOutline((int)b.x()-3,(int)b.y()-3,(int)b.width()+6,(int)b.height()+6,ThemeManager.alpha(0xFFED93DF,snap*.65f));
            if(active){
                g.fill((int)(b.x()+b.width())-5,(int)(b.y()+b.height())-5,(int)(b.x()+b.width())+1,(int)(b.y()+b.height())+1,0xFFED93DF);
                if(b.y()>48)g.drawString(font,tr("widget."+selected),(int)b.x(),(int)b.y()-11,ThemeManager.TEXT,false);
            }
        }
        if(chromeVisible){
            float inspectorFade=animate?AnimationEngine.easeOut((now-inspectorOpened)/230_000_000f):1;
            for(var control:controls)control.setAlpha(inspectorFade);
            g.fill(0,0,width,38,0xD00A0911);g.fill(0,height-36,width,height,0xD00A0911);
            GlassRenderer.panel(g,panelX,40,width-panelX,height-78,draft.theme,1,draft.accent,draft.secondaryAccent,false);
            super.render(g,mx,my,delta);
            BrandMark.draw(g,6,6,27,1);
            String hovered=null;for(var control:controls)if(control.visible&&control.isMouseOver(mx,my))hovered=control.getMessage().getString();
            tooltip.render(g,font,hovered,mx,my,draft);
        }else chromeToggle.render(g,mx,my,delta);

        }
    }
    @Override public void onClose(){minecraft.setScreen(parent);}
    @Override public boolean isPauseScreen(){return false;}
}
