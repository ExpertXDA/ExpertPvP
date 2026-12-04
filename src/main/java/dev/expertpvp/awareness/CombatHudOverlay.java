package dev.expertpvp.awareness;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.hud.HudElement;
import dev.expertpvp.hud.HudManager;
import dev.expertpvp.mixin.ContainerBoundsAccessor;
import dev.expertpvp.visual.AnimationEngine;
import dev.expertpvp.visual.ThemeManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;

/** One owner draws the combat HUD while it moves out of, or returns to, its gameplay positions. */
public final class CombatHudOverlay {
    private static final String ATTACK="attack", ARMOR="armor", HEALTH="health";
    private record Position(float x,float y,float scale) { }
    private record Positions(Position food,Position attack,Position armor,Position health) { }
    private static final class Motion {
        private final AnimationEngine.Channel x=new AnimationEngine.Channel();
        private final AnimationEngine.Channel y=new AnimationEngine.Channel();
        private final AnimationEngine.Channel scale=new AnimationEngine.Channel();
        void reset(Position p){x.reset(p.x());y.reset(p.y());scale.reset(p.scale());}
        Position update(Position p,long now,boolean animate){
            return new Position(x.update(p.x(),now,.32,animate),y.update(p.y(),now,.32,animate),
                scale.update(p.scale(),now,.32,animate));
        }
    }

    private final Motion food=new Motion(), attack=new Motion(), armor=new Motion(), health=new Motion();
    private Positions home;
    private boolean moving;

    public static boolean supported(Screen screen){
        return screen instanceof ChatScreen || screen instanceof InventoryScreen || screen instanceof CreativeModeInventoryScreen;
    }
    public static boolean carries(String id){
        return ATTACK.equals(id)||ARMOR.equals(id)||HEALTH.equals(id);
    }
    public boolean owns(Minecraft mc){
        return supported(mc.screen)||mc.screen==null&&moving;
    }
    public void clear(){home=null;moving=false;}

    public void beforeHud(GuiGraphics g,ExpertPvPClient app) {
        Minecraft mc=Minecraft.getInstance();
        if(mc.player==null||mc.options.hideGui||mc.screen!=null&&!supported(mc.screen)){clear();return;}
        if(supported(mc.screen))return;
        home=gameplay(g,app);
        if(moving)render(g,app,home,false);
    }

    public void afterScreen(GuiGraphics g,ExpertPvPClient app,Screen screen) {
        Minecraft mc=Minecraft.getInstance();
        if(!supported(screen)||mc.player==null||mc.options.hideGui)return;
        if(!moving){
            if(home==null)home=gameplay(g,app);
            food.reset(home.food());attack.reset(home.attack());armor.reset(home.armor());health.reset(home.health());
            moving=true;
        }
        render(g,app,menu(g,app,screen),true);
    }

    private static Positions gameplay(GuiGraphics g,ExpertPvPClient app) {
        return new Positions(new Position(g.guiWidth()/2+91,g.guiHeight()-39,1),
            bounds(g,app,ATTACK),bounds(g,app,ARMOR),bounds(g,app,HEALTH));
    }

    private static Position bounds(GuiGraphics g,ExpertPvPClient app,String name){
        var b=app.hud().bounds(app.hud().registry.get(name),app.config().get(),app.state(),g.guiWidth(),g.guiHeight());
        return new Position(b.x(),b.y(),b.scale());
    }

    private static Positions menu(GuiGraphics g,ExpertPvPClient app,Screen screen) {
        int width=g.guiWidth(),height=g.guiHeight();
        var config=app.config().get();
        float attackScale=config.widgets.get(ATTACK).scale, armorScale=config.widgets.get(ARMOR).scale;
        float attackWidth=app.hud().registry.get(ATTACK).width(config,app.state())*attackScale;
        float armorWidth=app.hud().registry.get(ARMOR).width(config,app.state());
        float armorHeight=app.hud().registry.get(ARMOR).height(config,app.state());
        float healthWidth=app.hud().registry.get(HEALTH).width(config,app.state());
        float healthHeight=app.hud().registry.get(HEALTH).height(config,app.state());
        var normal=gameplay(g,app);
        float healthScale=normal.health().scale();
        if(screen instanceof ChatScreen){
            int chatTop=Math.clamp(height-app.state().chatHeight-44,32,height-24);
            float right=Math.min(width-10,width/2f+53), y=chatTop-26;
            var armorAt=normal.armor();
            boolean overlap=armorAt.x()<app.state().chatWidth+8;
            float limit=overlap?chatTop-armorHeight*armorAt.scale()-7:height-armorHeight*armorAt.scale()-43;
            float healthX=Math.max(4,right-110-healthWidth*healthScale);
            float healthY=Math.max(4,Math.min(y-3,chatTop-healthHeight*healthScale-8));
            return new Positions(new Position(right,y,1),new Position(right-attackWidth,y+14,attackScale),
                new Position(armorAt.x(),Math.max(3,Math.min(armorAt.y(),limit)),armorAt.scale()),
                new Position(healthX,healthY,healthScale));
        }
        var box=(ContainerBoundsAccessor)screen;
        int left=box.expertpvp$left(), right=left+box.expertpvp$width(), top=box.expertpvp$top(), bottom=top+box.expertpvp$height();
        int rightTop=top+3;
        int effects=Minecraft.getInstance().player.getActiveEffects().size();
        boolean showsEffects=screen instanceof InventoryScreen inventory
            ? inventory.showsActiveEffects():((CreativeModeInventoryScreen)screen).showsActiveEffects();
        if(showsEffects&&effects>0){
            // Vanilla effects stack down the right edge, up to 132 pixels between the first and last row.
            rightTop=top+32+Math.min(132,33*(effects-1))+7;
        }
        int rightSpace=Math.max(0,width-right-13), leftSpace=Math.max(0,left-13);
        boolean rightSide=rightSpace>=armorWidth*armorScale||rightSpace>=leftSpace;
        float available=rightSide?rightSpace:leftSpace;
        float armorY=Math.max(4,rightSide?rightTop:top+3);
        armorScale=Math.min(armorScale,available/armorWidth);
        armorScale=Math.min(armorScale,Math.max(0,height-4-armorY)/armorHeight);
        float armorX=rightSide?right+7:left-7-armorWidth*armorScale;
        float healthSpace=rightSide?leftSpace:rightSpace;
        float healthY=Math.max(4,rightSide?top+3:rightTop);
        healthScale=Math.min(healthScale,healthSpace/healthWidth);
        healthScale=Math.min(healthScale,Math.max(0,height-4-healthY)/healthHeight);
        float healthX=rightSide?left-7-healthWidth*healthScale:right+7;
        float foodRight=Math.clamp(left+box.expertpvp$width()/2f+48,Math.min(104,width-3),width-3);
        float foodY=bottom+16;
        if(foodY+23>height)foodY=top>=38?top-30:bottom+3;
        return new Positions(new Position(foodRight,Math.min(height-20,foodY),1),
            new Position(foodRight-attackWidth,Math.min(height-8,foodY+14),attackScale),
            new Position(armorX,armorY,armorScale),new Position(healthX,healthY,healthScale));
    }

    private void render(GuiGraphics g,ExpertPvPClient app,Positions target,boolean open) {
        var config=app.config().get();
        var mc=Minecraft.getInstance();
        try(var scope=ThemeManager.scope(config,"hud",null)){
            long now=System.nanoTime();
            boolean animate=ThemeManager.animate(config);
            Position f=food.update(target.food(),now,animate);
            Position a=attack.update(target.attack(),now,animate);
            Position b=armor.update(target.armor(),now,animate);
            Position hp=health.update(target.health(),now,animate);
            if(!open&&arrived(f,target.food())&&arrived(a,target.attack())&&arrived(b,target.armor())&&arrived(hp,target.health())){
                // The vanilla food hook has already skipped this frame. Hand off ownership next frame.
                moving=false;
            }
            g.nextStratum();
            NutritionHud.renderShifted(g,mc.player,Math.round(f.y()),Math.round(f.x()),config);
            if(HudManager.aimVisible(mc))widget(g,app,config,ATTACK,a);
            widget(g,app,config,ARMOR,b);
            widget(g,app,config,HEALTH,hp);
        }
    }

    private static boolean arrived(Position a,Position b){
        return Math.abs(a.x()-b.x())<.05f&&Math.abs(a.y()-b.y())<.05f&&Math.abs(a.scale()-b.scale())<.001f;
    }

    private static void widget(GuiGraphics g,ExpertPvPClient app,ClientConfig config,String id,Position pos){
        var widget=config.widgets.get(id);
        if(!config.hudEnabled||!widget.enabled||pos.scale()<.15f||!app.state().present)return;
        g.nextStratum();
        g.pose().pushMatrix();
        try(var scope=ThemeManager.scope(config,"hud","hud."+id)){
            g.pose().translate(pos.x(),pos.y());
            g.pose().scale(pos.scale(),pos.scale());
            app.hud().registry.get(id).render(new HudElement.Context(g,Minecraft.getInstance(),config,widget,
                app.state(),app.keys(),false,.016,widget.opacity));
        } finally {
            g.pose().popMatrix();
        }
    }
}
