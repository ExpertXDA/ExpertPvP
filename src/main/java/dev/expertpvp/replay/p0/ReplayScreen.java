package dev.expertpvp.replay.p0;

import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.screens.GlassButton;
import dev.expertpvp.visual.DesignTokens;
import dev.expertpvp.visual.GlassRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * The synthetic replay demo keeps camera controls inside the screen.
 * Its only live reads compare entry identities and detect an unsafe lifecycle transition.
 */
public final class ReplayScreen extends Screen {
    private static ReplayScreen active;
    private final Screen parent;
    private final ReplayViewportRenderer renderer=new ReplayViewportRenderer();
    private final ReplayClock clock=new ReplayClock();
    private final ReplayCamera camera=new ReplayCamera();
    private final Set<Integer> held=new HashSet<>();
    private Object entryLevel,entryPlayer,entryConnection;
    private GlassButton pauseButton,speedButton;
    private boolean dragging;
    private String closeReason="";
    private int cameraPreset,speedIndex=2;
    private static final double[] SPEEDS={.1,.5,1,2,4};
    public ReplayScreen(Screen parent){
        super(Component.literal("ExpertReplay · Демонстрация"));this.parent=parent;
        entryLevel=minecraft.level;entryPlayer=minecraft.player;entryConnection=minecraft.getConnection();
    }
    public static ReplayScreen demo(Screen parent){return new ReplayScreen(parent);}
    public ReplayViewportRenderer renderer(){return renderer;}
    public ReplayViewportRenderer.Diagnostics diagnosticSnapshot(){return renderer.diagnosticSnapshot();}
    public ReplayCamera.Snapshot cameraSnapshot(){return camera.snapshot();}
    public ReplayClock clock(){return clock;}
    public String closeReason(){return closeReason;}
    public void seekUs(long timeUs){clock.seekUs(timeUs);renderer.invalidateScene();}
    public void setPaused(boolean paused){clock.setPaused(paused);updateLabels();}
    public void setCameraPreset(int preset){cameraPreset=Math.floorMod(preset,4);camera.preset(cameraPreset);}
    public void injectNextDrawFailure(){renderer.injectNextDrawFailure();}
    public void injectCloseDuringNextDraw(){renderer.injectCloseDuringNextDraw();}
    public void closeViewport(){
        renderer.close();held.clear();dragging=false;
        entryLevel=null;entryPlayer=null;entryConnection=null;
    }
    public static void onResourceReload(){
        Minecraft mc=Minecraft.getInstance();
        Runnable close=()->{if(active!=null)active.emergencyClose("RESOURCE_RELOAD");};
        if(mc.isSameThread())close.run();else mc.execute(close);
    }
    @Override public void added(){active=this;}
    @Override protected void init(){
        int y=height-46,w=Math.max(48,(width-39)/4),step=w+5;
        pauseButton=button(12,y,w,"",()->setPaused(!clock.paused()));
        button(12+step,y,w,"Камера",()->setCameraPreset(cameraPreset+1));
        speedButton=button(12+step*2,y,w,"",()->{
            speedIndex=(speedIndex+1)%SPEEDS.length;clock.setSpeed(SPEEDS[speedIndex]);updateLabels();
        });
        button(12+step*3,y,w,"Закрыть",this::onClose);updateLabels();
    }
    private GlassButton button(int x,int y,int w,String label,Runnable action){
        return addRenderableWidget(new GlassButton(x,y,w,22,Component.literal(label),action,()->ExpertPvPClient.instance().config().get()));
    }
    private void updateLabels(){
        if(pauseButton!=null)pauseButton.setMessage(Component.literal(clock.paused()?"▶ Играть":"Ⅱ Пауза"));
        if(speedButton!=null)speedButton.setMessage(Component.literal(String.format(Locale.ROOT,"%.1f×",clock.speed())));
    }
    private int viewportHeight(){return Math.max(1,height-139);}
    private int viewportWidth(){return Math.max(1,width-24);}
    private boolean inViewport(double x,double y){return x>=12&&x<width-12&&y>=54&&y<54+viewportHeight();}
    @Override public void tick(){
        if(renderer.diagnosticSnapshot().closed()){emergencyClose("VIEWPORT_CLOSED");return;}
        if(minecraft.level!=entryLevel||minecraft.player!=entryPlayer||minecraft.getConnection()!=entryConnection){
            emergencyClose("LIVE_CONTEXT_CHANGED");return;
        }
        if(minecraft.player!=null&&!minecraft.player.isAlive()){emergencyClose("PLAYER_DEATH");return;}
        float forward=axis(GLFW.GLFW_KEY_W,GLFW.GLFW_KEY_S),strafe=axis(GLFW.GLFW_KEY_D,GLFW.GLFW_KEY_A);
        float vertical=axis(GLFW.GLFW_KEY_E,GLFW.GLFW_KEY_Q);
        float length=(float)Math.sqrt(forward*forward+strafe*strafe+vertical*vertical);
        if(length>0)camera.move(forward/length,strafe/length,vertical/length,held.contains(GLFW.GLFW_KEY_LEFT_SHIFT)?.55f:.2f);
    }
    private float axis(int positive,int negative){return (held.contains(positive)?1:0)-(held.contains(negative)?1:0);}
    private void emergencyClose(String reason){
        closeReason=reason;closeViewport();
        // Returning to live play avoids reopening a stale parent tied to an old level/player.
        if(minecraft.screen==this)minecraft.setScreen(null);
    }
    @Override public boolean keyPressed(KeyEvent event){
        int key=event.key();
        if(key==GLFW.GLFW_KEY_ESCAPE){onClose();return true;}
        if(key==GLFW.GLFW_KEY_SPACE){setPaused(!clock.paused());return true;}
        if(key==GLFW.GLFW_KEY_LEFT){seekUs(clock.timeUs()-250_000);return true;}
        if(key==GLFW.GLFW_KEY_RIGHT){seekUs(clock.timeUs()+250_000);return true;}
        if(key==GLFW.GLFW_KEY_1||key==GLFW.GLFW_KEY_2||key==GLFW.GLFW_KEY_3){setCameraPreset(key-GLFW.GLFW_KEY_1);return true;}
        held.add(key);return true;
    }
    @Override public boolean keyReleased(KeyEvent event){held.remove(event.key());return true;}
    @Override public boolean charTyped(CharacterEvent event){return true;}
    @Override public boolean mouseClicked(MouseButtonEvent event,boolean doubleClick){
        if(inViewport(event.x(),event.y())){dragging=true;return true;}
        if(event.y()>=height-76&&event.y()<height-58&&event.x()>=12&&event.x()<=width-12){
            seekUs((long)(Math.clamp((event.x()-12)/Math.max(1,width-24),0,1)*ReplayClock.DURATION_US));return true;
        }
        return super.mouseClicked(event,doubleClick);
    }
    @Override public boolean mouseDragged(MouseButtonEvent event,double dx,double dy){
        if(dragging){camera.rotate(dx,dy);return true;}return super.mouseDragged(event,dx,dy);
    }
    @Override public boolean mouseReleased(MouseButtonEvent event){dragging=false;super.mouseReleased(event);return true;}
    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical){if(inViewport(x,y))camera.zoom(vertical);return true;}
    @Override public void render(GuiGraphics gui,int mouseX,int mouseY,float partialTick){
        var config=ExpertPvPClient.instance().config().get();
        gui.fill(0,0,width,height,0xA009111E);
        GlassRenderer.panel(gui,5,5,width-10,height-10,config.theme,1,config.accent,config.secondaryAccent,config.shadows);
        gui.drawString(font,title,12,12,DesignTokens.TEXT,false);
        String badge="Демонстрационная сцена · Упрощённые модели";
        gui.drawString(font,font.plainSubstrByWidth(badge,Math.max(1,width-24)),12,28,0xFFFFD08D,false);
        clock.advance(System.nanoTime());
        double scale=minecraft.getWindow().getGuiScale();
        boolean drawn=renderer.render(gui,12,54,viewportWidth(),viewportHeight(),
            (int)Math.ceil(viewportWidth()*scale),(int)Math.ceil(viewportHeight()*scale),clock.timeUs(),camera);
        if(renderer.diagnosticSnapshot().closed()){
            emergencyClose(renderer.diagnosticSnapshot().lastError().isBlank()?"VIEWPORT_CLOSED":"RENDER_FAILURE");return;
        }
        if(!drawn){
            gui.fill(12,54,width-12,54+viewportHeight(),0xFF132336);
            String error=renderer.diagnosticSnapshot().lastError();
            gui.drawString(font,font.plainSubstrByWidth(error.isBlank()?"Viewport закрыт":error,Math.max(1,width-40)),20,64,0xFFFFA6AC,false);
        }
        int timelineY=height-72;
        gui.fill(12,timelineY,width-12,timelineY+4,0xFF263A4A);
        int progress=12+(int)((width-24)*clock.timeUs()/(double)ReplayClock.DURATION_US);
        gui.fill(12,timelineY,Math.max(13,progress),timelineY+4,0xFF78D5E9);
        String time=String.format(Locale.ROOT,"%.2f / 12.00 с · %s",clock.timeUs()/1_000_000.0,clock.paused()?"Пауза":"Пример в движении");
        gui.drawString(font,time,12,height-63,DesignTokens.SECONDARY,false);
        super.render(gui,mouseX,mouseY,partialTick);
        String help="ЛКМ/ПКМ: обзор · WASD + Q/E: полёт · колесо: FOV · Space: пауза · ←/→: шаг";
        gui.drawString(font,font.plainSubstrByWidth(help,Math.max(1,width-24)),12,height-16,DesignTokens.SECONDARY,false);
    }
    @Override public void onClose(){closeReason="USER_CLOSE";closeViewport();minecraft.setScreen(parent);}
    @Override public void removed(){closeViewport();if(active==this)active=null;}
    @Override public boolean isPauseScreen(){return false;}
    @Override public boolean isInGameUi(){return true;}
}
