package dev.expertpvp.replay.diagnostic;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.p0.ReplayCamera;
import dev.expertpvp.replay.p0.ReplayViewportRenderer;
import dev.expertpvp.replay.playback.SceneSnapshot;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import java.util.*;

/** Diagnostic view of a materialized recording. The caller supplies the scene. */
public final class ReplayDiagnosticScreen extends Screen {
    private static ReplayDiagnosticScreen active;
    private final Screen parent;
    private final ReplayDiagnosticGeometry geometry;
    private final ReplayViewportRenderer renderer;
    private final ReplayCamera camera=new ReplayCamera();
    private final Set<Integer> held=new HashSet<>();
    private Object entryLevel,entryPlayer,entryConnection;
    private long selectedTimeUs;
    private boolean dragging,closed;
    private String closeReason="";
    private String recordingState="",recordingDetail="";
    public ReplayDiagnosticScreen(SceneSnapshot scene,Map<Integer,BlockDefinition> blocks,Map<Integer,TypeDefinition> types,
                                  Map<Integer,EquipmentDescriptor> equipment,double focusX,double focusY,double focusZ){
        this(null,scene,blocks,types,equipment,focusX,focusY,focusZ);
    }
    public ReplayDiagnosticScreen(Screen parent,SceneSnapshot scene,Map<Integer,BlockDefinition> blocks,Map<Integer,TypeDefinition> types,
                                  Map<Integer,EquipmentDescriptor> equipment,double focusX,double focusY,double focusZ){
        super(Component.literal("ExpertReplay · Диагностика записи"));this.parent=parent;
        geometry=new ReplayDiagnosticGeometry(scene,blocks,types,equipment,focusX,focusY,focusZ);
        renderer=new ReplayViewportRenderer(geometry);selectedTimeUs=scene.stamp().timeUs();
        Minecraft mc=Minecraft.getInstance();entryLevel=mc.level;entryPlayer=mc.player;entryConnection=mc.getConnection();
    }
    public ReplayViewportRenderer renderer(){return renderer;}
    public ReplayDiagnosticGeometry.Diagnostics diagnostics(){return geometry.diagnostics();}
    public Map<String,ReplayDiagnosticGeometry.BlockGeometry> blockGeometry(){return geometry.blockGeometry();}
    public ReplayCamera.Snapshot cameraSnapshot(){return camera.snapshot();}
    public void setCameraPreset(int preset){camera.preset(preset);}
    public void setSnapshot(SceneSnapshot snapshot){geometry.setSnapshot(snapshot);selectedTimeUs=snapshot.stamp().timeUs();renderer.invalidateScene();}
    public void setInterpolatedSnapshots(SceneSnapshot before,SceneSnapshot after,long selectedTimeUs){
        geometry.setInterpolatedSnapshots(before,after,selectedTimeUs);this.selectedTimeUs=selectedTimeUs;renderer.invalidateScene();
    }
    public String closeReason(){return closeReason;}
    public void showRecordingState(String state,String detail){
        recordingState=Objects.requireNonNull(state);
        recordingDetail=Objects.requireNonNull(detail).replace('\n',' ').replace('\r',' ');
        if(recordingState.length()>64||recordingDetail.length()>1024)throw new IllegalArgumentException("Diagnostic status text limit");
    }
    @Override public void added(){active=this;}
    public static void onResourceReload(){
        Minecraft mc=Minecraft.getInstance();Runnable action=()->{if(active!=null)active.emergencyClose("RESOURCE_RELOAD");};
        if(mc.isSameThread())action.run();else mc.execute(action);
    }
    private void release(){
        if(closed)return;closed=true;renderer.close();held.clear();dragging=false;
        entryLevel=null;entryPlayer=null;entryConnection=null;
    }
    private void emergencyClose(String reason){closeReason=reason;release();if(minecraft.screen==this)minecraft.setScreen(null);}
    @Override public void tick(){
        if(renderer.diagnosticSnapshot().closed()){emergencyClose("VIEWPORT_CLOSED");return;}
        if(minecraft.level!=entryLevel||minecraft.player!=entryPlayer||minecraft.getConnection()!=entryConnection){emergencyClose("LIVE_CONTEXT_CHANGED");return;}
        if(minecraft.player!=null&&!minecraft.player.isAlive()){emergencyClose("PLAYER_DEATH");return;}
        float forward=axis(GLFW.GLFW_KEY_W,GLFW.GLFW_KEY_S),strafe=axis(GLFW.GLFW_KEY_D,GLFW.GLFW_KEY_A),vertical=axis(GLFW.GLFW_KEY_E,GLFW.GLFW_KEY_Q);
        float length=(float)Math.sqrt(forward*forward+strafe*strafe+vertical*vertical);
        if(length>0)camera.move(forward/length,strafe/length,vertical/length,.2f);
    }
    private float axis(int positive,int negative){return (held.contains(positive)?1:0)-(held.contains(negative)?1:0);}
    @Override public boolean keyPressed(KeyEvent event){
        if(event.key()==GLFW.GLFW_KEY_ESCAPE){onClose();return true;}
        if(event.key()>=GLFW.GLFW_KEY_1&&event.key()<=GLFW.GLFW_KEY_4){setCameraPreset(event.key()-GLFW.GLFW_KEY_1);return true;}
        held.add(event.key());return true;
    }
    @Override public boolean keyReleased(KeyEvent event){held.remove(event.key());return true;}
    @Override public boolean charTyped(CharacterEvent event){return true;}
    @Override public boolean mouseClicked(MouseButtonEvent event,boolean doubleClick){dragging=true;return true;}
    @Override public boolean mouseDragged(MouseButtonEvent event,double dx,double dy){if(dragging)camera.rotate(dx,dy);return true;}
    @Override public boolean mouseReleased(MouseButtonEvent event){dragging=false;return true;}
    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical){camera.zoom(vertical);return true;}
    @Override public void render(GuiGraphics gui,int mouseX,int mouseY,float partialTick){
        gui.fill(0,0,width,height,0xFF0C1623);gui.drawString(font,title,12,10,0xFFE7F2FA,false);
        String badge=recordingState.isBlank()?"РЕАЛЬНЫЕ ДАННЫЕ ЗАПИСИ · диагностические материалы и модели":recordingState+" · "+recordingDetail;
        gui.drawString(font,font.plainSubstrByWidth(badge,Math.max(1,width-24)),12,26,0xFFFFD18E,false);
        int vw=Math.max(1,width-24),vh=Math.max(1,height-112);double scale=minecraft.getWindow().getGuiScale();
        renderer.render(gui,12,44,vw,vh,(int)Math.ceil(vw*scale),(int)Math.ceil(vh*scale),selectedTimeUs,camera);
        if(renderer.diagnosticSnapshot().closed()){emergencyClose("RENDER_FAILURE: "+renderer.diagnosticSnapshot().lastError());return;}
        var d=geometry.diagnostics();
        String status=String.format(Locale.ROOT,"t=%.3f s · quads=%d · actors=%d · UNKNOWN=%d · OUTSIDE=%d",selectedTimeUs/1e6,d.nativeBlockQuads(),d.drawnEntities(),d.unknownCells(),d.outsideCells());
        gui.drawString(font,font.plainSubstrByWidth(status,Math.max(1,width-24)),12,height-58,0xFFD9EEF7,false);
        String fidelity=visibleFidelity(d.fidelity());
        gui.drawString(font,font.plainSubstrByWidth(fidelity,Math.max(1,width-24)),12,height-41,0xFFFFC581,false);
        gui.drawString(font,"WASD + Q/E · мышь: обзор · 1–4: камеры · Esc: закрыть",12,height-22,0xFF9DB7CB,false);
    }
    public static String visibleFidelity(List<String> flags){
        for(String prefix:List.of("MISSING_RESOURCE","RESOURCE_PACK_MISMATCH","UNRESOLVED","GAP","UNSUPPORTED","PARTIAL","UNKNOWN","MISSING_SKIN"))
            for(String flag:flags)if(flag.startsWith(prefix))return flag;
        return "DIAGNOSTIC: crop, flat materials, limited rigs";
    }
    @Override public void onClose(){closeReason="USER_CLOSE";release();minecraft.setScreen(parent);}
    @Override public void removed(){release();if(active==this)active=null;}
    @Override public boolean isPauseScreen(){return false;}
    @Override public boolean isInGameUi(){return true;}
}
