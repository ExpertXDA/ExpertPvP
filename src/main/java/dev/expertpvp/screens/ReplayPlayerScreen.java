package dev.expertpvp.screens;

import dev.expertpvp.i18n.UiText;
import dev.expertpvp.appearance.*;
import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.p0.*;
import dev.expertpvp.replay.player.*;
import dev.expertpvp.replay.playback.*;
import dev.expertpvp.replay.render.*;
import dev.expertpvp.replay.render.resources.ReplayEquipmentResources;
import dev.expertpvp.replay.render.resources.ReplayCachedSkinResources;
import dev.expertpvp.replay.storage.library.ReplayStorageService.ReadPermit;
import dev.expertpvp.visual.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.*;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.equipment.EquipmentAssets;
import org.lwjgl.glfw.GLFW;
import java.nio.file.Path;
import java.util.*;

/** Complete viewer input belongs to this non-pausing Screen. The server player and camera are never changed. */
public final class ReplayPlayerScreen extends Screen {
    public record RenderOrigin(double x,double y,double z) { }
    private static ReplayPlayerScreen active;
    private static final Set<ReplayPlayerScreen> retiring=Collections.newSetFromMap(new IdentityHashMap<>());
    private final Screen parent;
    private final ExpertPvPClient app;
    private final Path path;
    private final ReadPermit readPermit;
    private final Stamp initial;
    private final ReplayPlayerController controller;
    private final ReplayCamera camera=new ReplayCamera(256,-128,256,512);
    private final Map<String,ControlRect> controls=new LinkedHashMap<>();
    private final Set<Integer> held=new HashSet<>();
    private ReplayWorldGeometry geometry;
    private ReplayViewportRenderer viewport;
    private ReplayCachedSkinResources.Snapshot skinSnapshot;
    private ReplayFileSource.Selection pending;
    private RenderSceneLease current;
    private UiViewport canvas;
    private Object entryLevel,entryPlayer,entryConnection;
    private boolean opened,closed,dragging,hasOrigin,hasActorFocus,childOpen;
    private double originX,originY,originZ;
    private long epoch=-1;
    private UUID followed;
    private int roundCursor;
    private Stamp lastClickedMarker;
    private String error="",closeReason="";
    public ReplayPlayerScreen(Screen parent,ExpertPvPClient app,Path path){this(parent,app,path,null);}
    public ReplayPlayerScreen(Screen parent,ExpertPvPClient app,Path path,Stamp initial){
        this(parent,app,path,initial,ReplayPlayerController.IoHook.NONE);
    }
    public ReplayPlayerScreen(Screen parent,ExpertPvPClient app,Path path,Stamp initial,ReplayPlayerController.IoHook ioHook){
        this(parent,app,Objects.requireNonNull(path),null,initial,ioHook);
    }
    public ReplayPlayerScreen(Screen parent,ExpertPvPClient app,ReadPermit permit){this(parent,app,permit,null);}
    public ReplayPlayerScreen(Screen parent,ExpertPvPClient app,ReadPermit permit,Stamp initial){this(parent,app,permit,initial,ReplayPlayerController.IoHook.NONE);}
    public ReplayPlayerScreen(Screen parent,ExpertPvPClient app,ReadPermit permit,Stamp initial,ReplayPlayerController.IoHook ioHook){
        this(parent,app,Objects.requireNonNull(permit).path(),permit,initial,ioHook);
    }
    private ReplayPlayerScreen(Screen parent,ExpertPvPClient app,Path path,ReadPermit permit,Stamp initial,ReplayPlayerController.IoHook ioHook){
        super(Component.literal("ExpertReplay"));this.parent=parent;this.app=Objects.requireNonNull(app);this.path=path;this.readPermit=permit;this.initial=initial;
        controller=new ReplayPlayerController(app.matchModules().managedBudget(),ioHook);
        try{Minecraft mc=Minecraft.getInstance();entryLevel=mc.level;entryPlayer=mc.player;entryConnection=mc.getConnection();retiring.add(this);}
        catch(RuntimeException failure){if(permit!=null)permit.close();controller.close();throw failure;}
    }
    public ReplayPlayerController controller(){return controller;}public ReplayViewportRenderer viewport(){return viewport;}
    public ReplayWorldGeometry geometry(){return geometry;}public ReplayCamera.Snapshot cameraSnapshot(){return camera.snapshot();}
    public Optional<UUID> followedParticipant(){return Optional.ofNullable(followed);}
    public RenderOrigin renderOrigin(){return new RenderOrigin(originX,originY,originZ);}
    public ReplayCachedSkinResources.Snapshot skinSnapshot(){return skinSnapshot;}
    public Map<String,ControlRect> controls(){var result=new LinkedHashMap<String,ControlRect>();controls.forEach((key,value)->result.put(key,canvas.actual(value)));return Map.copyOf(result);}
    public String closeReason(){return closeReason;}public boolean resourcesReleased(){return controller.resourcesReleased()&&(readPermit==null||readPermit.confirmedClosed())&&(viewport==null||viewport.diagnosticSnapshot().resourcesFreed());}
    public boolean closed(){return closed;}
    public static boolean hasActiveViewerReference(){return active!=null;}
    public boolean holdsPublishedSceneReference(){return current!=null;}
    public static void closeActiveForMatch(){if(active!=null)active.emergencyClose("NEW_MATCH");}
    public static boolean captureMayStart(){return retiring.stream().noneMatch(screen->screen.closed&&!screen.resourcesReleased());}
    public static void pumpRetirements(){for(var screen:List.copyOf(retiring))if(screen.closed){screen.release();if(screen.resourcesReleased())retiring.remove(screen);}}
    @Override protected void init(){
        canvas=UiViewport.fit(width,height);controls.clear();clearWidgets();int w=canvas.canvasWidth(),h=canvas.canvasHeight();
        button("close",w-82,10,70,UiText.tr("expertpvp.ui.close_a7a40336"),this::onClose);button("details",w-164,10,76,UiText.tr("expertpvp.ui.quality_43c69600"),this::details);
        button("step-back",12,h-43,30,"‹",controller::stepBackward);button("play",46,h-43,62,"▶ / Ⅱ",()->controller.paused(!controller.clock().paused()));button("step-forward",112,h-43,30,"›",controller::stepForward);
        button("speed",148,h-43,56,UiText.tr("expertpvp.ui.speed_70e98e32"),this::cycleSpeed);button("camera",210,h-43,100,UiText.tr("expertpvp.ui.camera_ac9b1450"),this::cycleCamera);
        button("round",316,h-43,Math.max(94,w-328),UiText.tr("expertpvp.ui.round_ecb79985"),this::nextRound);
        controls.put("timeline",new ControlRect(12,h-76,w-24,18));controls.put("viewport",new ControlRect(12,47,w-24,Math.max(32,h-150)));
        if(!opened&&!closed){opened=true;if(readPermit==null)controller.open(path,initial);else controller.open(readPermit,initial);}
    }
    private void button(String id,int x,int y,int w,String text,Runnable action){controls.put(id,new ControlRect(x,y,w,22));addRenderableWidget(new GlassButton(x,y,w,22,Component.literal(text),()->{try{action.run();}catch(RuntimeException failure){error=failure.getMessage();}},()->ThemeEngine.legacyDraft(app.appearance().get(),app.config().get(),serverId(),"replay",null)));}
    private String serverId(){return app.duels().server()==null?null:app.duels().server().id;}
    private void cycleSpeed(){double[] speeds={.1,.5,1,2,4};double selected=controller.clock().speed();int at=0;while(at<speeds.length&&speeds[at]!=selected)at++;controller.speed(speeds[(at+1)%speeds.length]);}
    private void nextRound(){controller.info().ifPresent(info->{var rounds=info.boundaries().stream().filter(event->event.event() instanceof MatchRoundEvent boundary&&boundary.signal()==MatchSignal.ROUND_START).toList();if(!rounds.isEmpty()){var event=rounds.get(Math.floorMod(roundCursor++,rounds.size()));controller.paused(true);controller.seek(event.stamp());}});}
    public List<Stamp> timelineMarkers(){return controller.info().map(info->{var result=new ArrayList<Stamp>();for(var event:info.boundaries())result.add(event.stamp());if(initial!=null&&!result.contains(initial))result.add(initial);result.sort(Comparator.naturalOrder());return List.copyOf(result);}).orElse(List.of());}
    private int markerX(Stamp marker,ControlRect line){long start=controller.clock().startUs(),end=controller.clock().endUs();return line.x()+(int)(line.width()*(end==start?0:(marker.timeUs()-start)/(double)(end-start)));}
    private boolean clickMarker(double x,ControlRect line){
        var markers=timelineMarkers();int nearest=Integer.MAX_VALUE;var hits=new ArrayList<Stamp>();
        for(var marker:markers){int distance=(int)Math.round(Math.abs(markerX(marker,line)-x));if(distance>4)continue;if(distance<nearest){nearest=distance;hits.clear();}if(distance==nearest)hits.add(marker);}
        if(hits.isEmpty())return false;int at=lastClickedMarker==null?-1:hits.indexOf(lastClickedMarker);var target=hits.get((at+1)%hits.size());lastClickedMarker=target;controller.paused(true);controller.seek(target);return true;
    }
    private void cycleCamera(){
        if(current==null)return;var players=current.before().entities().values().stream().filter(entity->entity.spawn().participantUuid()!=null&&Optional.ofNullable(current.types().get(entity.typeId())).map(type->type.typeKey().equals("minecraft:player")).orElse(false)).map(entity->entity.spawn().participantUuid()).distinct().sorted().toList();
        if(players.isEmpty()){followed=null;return;}int at=followed==null?-1:players.indexOf(followed);followed=at+1<players.size()?players.get(at+1):null;
    }
    private void details(){if(geometry==null){error=controller.diagnostics().error();return;}controller.paused(true);held.clear();dragging=false;childOpen=true;var flags=new ArrayList<>(geometry.fidelity());if(followed!=null)flags.add("APPROXIMATE_CAMERA_FOV_AND_BOB");if(recoveredPartial()){flags.add("RECOVERED_PARTIAL");flags.add("NO_AUTHORITATIVE_OUTCOME");}minecraft.setScreen(new ReplayQualityScreen(this,app,flags));}
    public boolean recoveredPartial(){return readPermit!=null&&readPermit.publication()==dev.expertpvp.replay.storage.library.StorageModel.Publication.RECOVERED_PARTIAL;}
    private void receive(){
        if(pending==null)pending=controller.poll().orElse(null);if(pending==null)return;
        try{
            var scene=pending.before();var pose=scene.entities().keySet().stream().sorted(SceneSnapshot.TRACK_ORDER).map(track->SpatialInterpolation.pose(scene,track).orElse(null)).filter(Objects::nonNull).findFirst().orElse(null);
            long selectedEpoch=scene.epoch()==null?-1:scene.epoch().epochId();boolean reposition=!hasOrigin||selectedEpoch!=epoch||pose!=null&&(!hasActorFocus||Math.abs(pose.x()-originX)>128||Math.abs(pose.z()-originZ)>128);
            if(reposition){
                var focal=scene.entities().values().stream().filter(entity->Optional.ofNullable(pending.types().get(entity.typeId())).map(type->type.typeKey().equals("minecraft:player")).orElse(false)).map(entity->SpatialInterpolation.pose(scene,entity.track()).orElse(null)).filter(Objects::nonNull).toList();
                double fx=focal.isEmpty()?(pose==null?(scene.epoch()==null?0:scene.epoch().originX()):pose.x()):focal.stream().mapToDouble(SpatialInterpolation.SpatialPose::x).average().orElseThrow();
                double fy=focal.isEmpty()?(pose==null?(scene.epoch()==null?0:scene.epoch().originY()):pose.y()):focal.stream().mapToDouble(SpatialInterpolation.SpatialPose::y).average().orElseThrow();
                double fz=focal.isEmpty()?(pose==null?(scene.epoch()==null?0:scene.epoch().originZ()):pose.z()):focal.stream().mapToDouble(SpatialInterpolation.SpatialPose::z).average().orElseThrow();
                originX=Math.floor(fx/64)*64;originY=Math.floor(fy/16)*16;originZ=Math.floor(fz/64)*64;epoch=selectedEpoch;hasOrigin=true;hasActorFocus=pose!=null;
                camera.pose((float)(fx-originX)+7.8f,(float)(fy-originY)+6.5f,(float)(fz-originZ)+10.5f,-143.39293f,-24.096247f,58);
            }
            if(geometry==null){
                var selected=new HashMap<Integer,EquipmentDescriptor>();for(var entity:scene.entities().values())for(int id:entity.equipment().values()){var descriptor=pending.equipment().get(id);if(descriptor!=null)selected.put(id,descriptor);}
                var armor=new HashSet<>(NativeReplayActors.equipmentKeys(selected));armor.addAll(List.of(EquipmentAssets.LEATHER,EquipmentAssets.COPPER,EquipmentAssets.CHAINMAIL,EquipmentAssets.IRON,EquipmentAssets.GOLD,EquipmentAssets.DIAMOND,EquipmentAssets.TURTLE_SCUTE,EquipmentAssets.NETHERITE,EquipmentAssets.ARMADILLO_SCUTE,EquipmentAssets.ELYTRA));
                var biomes=new HashMap<String,net.minecraft.world.level.biome.Biome>();if(minecraft.getConnection()!=null){var registry=minecraft.getConnection().registryAccess().lookupOrThrow(Registries.BIOME);for(var entry:registry.entrySet()){if(biomes.size()>=1024)break;biomes.put(entry.getKey().identifier().toString(),entry.getValue());}}
                var candidates=controller.info().map(ReplayFileSource.Info::participants).orElse(Set.of());skinSnapshot=ReplayCachedSkinResources.snapshot(candidates);
                geometry=new ReplayWorldGeometry(app.matchModules().managedBudget(),skinSnapshot.skins(),ReplayEquipmentResources.snapshot(armor),biomes);viewport=new ReplayViewportRenderer(geometry);
            }
            RenderSceneLease lease=new RenderSceneLease(pending.before(),pending.after(),pending.selected(),pending.blocks(),pending.types(),pending.equipment(),originX,originY,originZ,pending.beforeHash(),pending.afterHash(),pending.worldIdentity(),pending::close);
            if(!geometry.trySetSceneLease(lease))return;current=lease;pending=null;viewport.invalidateScene();
        }catch(RuntimeException|java.io.IOException failure){error=UiText.tr("expertpvp.ui.could_not_display_scene_f4e119e1")+failure.getMessage();if(pending!=null){pending.close();pending=null;}}
    }
    @Override public void added(){active=this;childOpen=false;}
    public static void onResourceReload(){var mc=Minecraft.getInstance();Runnable close=()->{if(active!=null)active.emergencyClose("RESOURCE_RELOAD");};if(mc.isSameThread())close.run();else mc.execute(close);}
    @Override public void tick(){
        if(closed)return;
        if(minecraft.level!=entryLevel||minecraft.player!=entryPlayer||minecraft.getConnection()!=entryConnection){emergencyClose("LIVE_CONTEXT_CHANGED");return;}
        if(minecraft.player!=null&&!minecraft.player.isAlive()){emergencyClose("PLAYER_DEATH");return;}
        if(followed==null){float speed=held.contains(GLFW.GLFW_KEY_LEFT_SHIFT)?.8f:.2f;camera.move(axis(GLFW.GLFW_KEY_W,GLFW.GLFW_KEY_S),axis(GLFW.GLFW_KEY_D,GLFW.GLFW_KEY_A),axis(GLFW.GLFW_KEY_E,GLFW.GLFW_KEY_Q),speed);}
    }
    private void followCamera(){
        if(geometry==null||current==null)return;
        var entity=followed==null?null:current.before().entities().values().stream().filter(value->followed.equals(value.spawn().participantUuid())).findFirst().orElse(null);
        geometry.viewpointTrack(entity==null?null:entity.track());
        if(entity!=null)geometry.spatialPose(entity.track()).ifPresent(pose->ReplayViewpoint.apply(camera,pose,entity.fields(),originX,originY,originZ));
    }
    private float axis(int positive,int negative){return(held.contains(positive)?1:0)-(held.contains(negative)?1:0);}
    @Override public void render(GuiGraphics gui,int mx,int my,float delta){
        if(closed)return;controller.advance(System.nanoTime());receive();followCamera();var draft=ThemeEngine.legacyDraft(app.appearance().get(),app.config().get(),serverId(),"replay",null);
        try(var scope=ThemeManager.scope(draft,"replay",null)){
            int x=(int)canvas.logicalX(mx),y=(int)canvas.logicalY(my),w=canvas.canvasWidth(),h=canvas.canvasHeight();gui.fill(0,0,width,height,ThemeManager.color(AppearanceState.Token.BACKGROUND,0xFF080E19));gui.pose().pushMatrix();gui.pose().translate((float)canvas.offsetX(),(float)canvas.offsetY());gui.pose().scale((float)canvas.scale(),(float)canvas.scale());
            GlassRenderer.panel(gui,6,5,w-12,h-10,draft.theme,1,draft.accent,draft.secondaryAccent,true);gui.drawString(font,"ExpertReplay",17,17,ThemeManager.textColor(0xFFF0F1FA),false);
            ControlRect area=controls.get("viewport");if(viewport!=null&&current!=null){double scale=minecraft.getWindow().getGuiScale()*canvas.scale();viewport.render(gui,area.x(),area.y(),area.width(),area.height(),Math.max(1,(int)Math.ceil(area.width()*scale)),Math.max(1,(int)Math.ceil(area.height()*scale)),current.selected().timeUs(),camera);}
            else gui.drawCenteredString(font,controller.diagnostics().state()==ReplayPlayerController.State.ERROR?UiText.tr("expertpvp.ui.could_not_open_recording_c18b4a8e"):UiText.tr("expertpvp.ui.loading_recording_b947ece5"),w/2,h/2,0xFFBBD8EE);
            ControlRect line=controls.get("timeline");long start=controller.clock().startUs(),end=controller.clock().endUs(),now=controller.clock().timeUs();gui.fill(line.x(),line.y()+8,line.x()+line.width(),line.y()+11,0x70435B75);int cursor=line.x()+(int)(line.width()*(end==start?0:(now-start)/(double)(end-start)));gui.fill(cursor-2,line.y()+3,cursor+2,line.y()+16,0xFF71D9FF);
            controller.info().ifPresent(info->{for(var event:info.boundaries()){int mark=markerX(event.stamp(),line);gui.fill(mark-1,line.y()+5,mark+2,line.y()+14,0xFFDCA5FF);}});
            if(initial!=null){int mark=markerX(initial,line);gui.fill(mark-2,line.y()+2,mark+3,line.y()+16,0xFFFFCD75);}
            String state=String.format(Locale.ROOT,"%.2f / %.2f %s   ·   %s×   ·   %s",(now-start)/1e6,(end-start)/1e6,dev.expertpvp.review.ReviewText.unit("s"),controller.clock().speed(),followed==null?UiText.tr("expertpvp.ui.free_camera_c62293c3"):UiText.tr("expertpvp.ui.participant_view_approx_af11825e"));gui.drawString(font,font.plainSubstrByWidth(state,w-28),14,h-93,0xFFC2D5E8,false);
            String warning=error.isBlank()?controller.diagnostics().error():error;if(warning.isBlank()&&recoveredPartial())warning=UiText.tr("expertpvp.ui.recovered_partial_recovered_fragment_match_outcome_i_82062c89");if(warning.isBlank()&&geometry!=null&&geometry.diagnostics().pendingCells()>0){var d=geometry.diagnostics();long total=d.builtCells()+d.pendingCells();warning=String.format(Locale.ROOT,UiText.tr("expertpvp.replay.loading_world"),total==0?0:Math.min(99,d.builtCells()*100/total),d.cachedSections());}if(warning.isBlank()&&geometry!=null&&!geometry.fidelity().isEmpty())warning=UiText.tr("expertpvp.ui.recording_limitations_see_quality_ebd9ffbe");if(!warning.isBlank())gui.drawString(font,font.plainSubstrByWidth(warning,w-24),12,34,0xFFFFCD75,false);
            super.render(gui,x,y,delta);gui.pose().popMatrix();
        }
        if(viewport!=null&&viewport.diagnosticSnapshot().closed())emergencyClose("VIEWPORT_FAILED");
    }
    private MouseButtonEvent logical(MouseButtonEvent event){return new MouseButtonEvent(canvas.logicalX(event.x()),canvas.logicalY(event.y()),event.buttonInfo());}
    @Override public boolean mouseClicked(MouseButtonEvent event,boolean twice){event=logical(event);if(event.button()==0&&controls.get("timeline").contains(event.x(),event.y())){ControlRect line=controls.get("timeline");if(clickMarker(event.x(),line))return true;controller.paused(true);controller.seekUs(controller.clock().startUs()+(long)((controller.clock().endUs()-controller.clock().startUs())*Math.clamp((event.x()-line.x())/line.width(),0,1)));return true;}if(controls.get("viewport").contains(event.x(),event.y())){dragging=true;followed=null;return true;}return super.mouseClicked(event,twice);}
    @Override public boolean mouseDragged(MouseButtonEvent event,double dx,double dy){if(dragging){camera.rotate(dx/canvas.scale(),dy/canvas.scale());return true;}return super.mouseDragged(logical(event),dx/canvas.scale(),dy/canvas.scale());}
    @Override public boolean mouseReleased(MouseButtonEvent event){dragging=false;return super.mouseReleased(logical(event));}
    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical){camera.zoom(vertical);return true;}
    @Override public boolean keyPressed(KeyEvent event){if(event.key()==GLFW.GLFW_KEY_ESCAPE){onClose();return true;}if(event.key()==GLFW.GLFW_KEY_SPACE){controller.paused(!controller.clock().paused());return true;}if(event.key()==GLFW.GLFW_KEY_RIGHT){controller.stepForward();return true;}if(event.key()==GLFW.GLFW_KEY_LEFT){controller.stepBackward();return true;}if(super.keyPressed(event))return true;held.add(event.key());return true;}
    @Override public boolean keyReleased(KeyEvent event){held.remove(event.key());return true;}@Override public boolean charTyped(CharacterEvent event){return true;}
    private void release(){
        if(!closed){closed=true;held.clear();dragging=false;entryLevel=entryPlayer=entryConnection=null;}
        if(active==this)active=null;current=null;
        if(pending!=null)try{pending.close();pending=null;}catch(RuntimeException failure){error=UiText.tr("expertpvp.ui.frame_release_deferred_0675b48b")+failure;}
        try{if(viewport!=null)viewport.close();}catch(RuntimeException failure){error=UiText.tr("expertpvp.ui.image_release_deferred_d57312b5")+failure;}
        try{if(viewport==null&&geometry!=null)geometry.close();}catch(RuntimeException failure){error=UiText.tr("expertpvp.ui.scene_release_deferred_c5888ec5")+failure;}
        try{controller.close();}catch(RuntimeException failure){error=UiText.tr("expertpvp.ui.recording_close_deferred_fe8e7bc4")+failure;}
        if(!opened&&readPermit!=null)readPermit.close();
    }
    public void emergencyClose(String reason){closeReason=reason;release();if(minecraft!=null&&minecraft.screen==this)minecraft.setScreen(null);}
    @Override public void onClose(){closeReason="USER_CLOSE";release();minecraft.setScreen(parent);}
    @Override public void removed(){if(!childOpen){release();if(active==this)active=null;}}
    @Override public boolean isPauseScreen(){return false;}
}
