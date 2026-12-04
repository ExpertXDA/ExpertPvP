package dev.expertpvp.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.awareness.NutritionHud;
import dev.expertpvp.awareness.CombatHudOverlay;
import com.llamalad7.mixinextras.sugar.Local;
import org.spongepowered.asm.mixin.Unique;
import dev.expertpvp.duel.DuelDetector;
import dev.expertpvp.hud.HudManager;
import net.minecraft.client.*;
import net.minecraft.client.gui.*;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Gui.class)
public abstract class GuiMixin {
    @org.spongepowered.asm.mixin.Unique private String expertpvp$previousTitle="",expertpvp$previousSubtitle="";
    @Inject(method="setTitle",at=@At("HEAD"))
    private void expertpvp$title(Component text,CallbackInfo ci){
        String next=text==null?"":text.getString();removed(DuelDetector.Source.TITLE,expertpvp$previousTitle,next);
        expertpvp$previousTitle=next;observe(DuelDetector.Source.TITLE,text);
    }
    @Inject(method="setSubtitle",at=@At("HEAD"))
    private void expertpvp$subtitle(Component text,CallbackInfo ci){
        String next=text==null?"":text.getString();removed(DuelDetector.Source.SUBTITLE,expertpvp$previousSubtitle,next);
        expertpvp$previousSubtitle=next;observe(DuelDetector.Source.SUBTITLE,text);
    }
    @Inject(method="clearTitles",at=@At("HEAD"))
    private void expertpvp$clearTitles(CallbackInfo ci){
        removed(DuelDetector.Source.TITLE,expertpvp$previousTitle,"");removed(DuelDetector.Source.SUBTITLE,expertpvp$previousSubtitle,"");
        expertpvp$previousTitle=expertpvp$previousSubtitle="";
    }
    private static void removed(DuelDetector.Source source,String previous,String next){
        var app=ExpertPvPClient.instance();
        if(app!=null&&!previous.isEmpty()&&!previous.equals(next))app.observeDuel(dev.expertpvp.duel.DuelEvent.Source.valueOf(source.name()),previous,dev.expertpvp.duel.DuelEvent.Change.DISAPPEARED);
    }
    private static void observe(DuelDetector.Source source,Component text){
        var app=ExpertPvPClient.instance();if(app!=null&&text!=null)app.observeDuel(dev.expertpvp.duel.DuelEvent.Source.valueOf(source.name()),text.getString(),dev.expertpvp.duel.DuelEvent.Change.APPEARED);
    }
    private static boolean custom(String id){
        var app=ExpertPvPClient.instance();var mc=Minecraft.getInstance();
        return app!=null&&HudManager.aimVisible(mc)
            &&((app.config().get().hudEnabled&&HudManager.visible(mc,app.config().get().widgets.get(id)))
            ||(mc.screen==null&&app.hud().isRendered(id)));
    }
    private static boolean replacing(String id){
        var app=ExpertPvPClient.instance();var mc=Minecraft.getInstance();
        if(app==null||mc.player==null)return false;
        var c=mc.screen instanceof dev.expertpvp.screens.HudEditorScreen editor?editor.draft():app.config().get();
        return switch(id){case "health"->c.hideVanillaHealth;case "armor"->c.hideVanillaArmor;case "effects"->c.hideVanillaEffects;default->false;}
            &&(mc.screen instanceof dev.expertpvp.screens.HudEditorScreen?c.widgets.get(id).enabled:
            (c.hudEnabled&&(HudManager.visible(mc,c.widgets.get(id))
                ||CombatHudOverlay.carries(id)&&c.widgets.get(id).enabled&&app.combatHud().owns(mc)))
            ||(mc.screen==null&&app.hud().isRendered(id)));
    }
    @Inject(method="renderHearts",at=@At("HEAD"),cancellable=true)
    private void expertpvp$health(GuiGraphics g,Player player,int x,int y,int rowHeight,int regen,float max,int hp,int displayed,int absorption,boolean blink,CallbackInfo ci){
        expertpvp$forecastHearts=0;
        if(player!=Minecraft.getInstance().player)return;
        if(replacing("health")){ci.cancel();return;}
        var app=ExpertPvPClient.instance();
        if(app!=null){
            float gain=NutritionHud.healthGain(player,app.config().get());
            if(gain>0)expertpvp$forecastHearts=net.minecraft.util.Mth.ceil(Math.min(max,player.getHealth()+gain));
        }
    }
    @Unique private int expertpvp$forecastHearts;
    @Inject(method="renderHearts",at=@At(value="INVOKE",target="Lnet/minecraft/client/gui/Gui;renderHeart(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/client/gui/Gui$HeartType;IIZZZ)V",ordinal=0,shift=At.Shift.AFTER))
    private void expertpvp$heartForecast(GuiGraphics g,Player player,int x,int y,int rowHeight,int regen,float max,int hp,int displayed,int absorption,boolean blink,CallbackInfo ci,
                                         @Local(index=17) int slot,@Local(index=20) int drawnX,@Local(index=21) int drawnY){
        int offset=slot*2;
        if(expertpvp$forecastHearts>offset&&expertpvp$forecastHearts>hp)
            NutritionHud.renderHeartPreview(g,drawnX,drawnY,Math.clamp(hp-offset,0,2),Math.clamp(expertpvp$forecastHearts-offset,0,2),
                ExpertPvPClient.instance().config().get().awareness.foodStyle,1);
    }
    @Inject(method="renderArmor",at=@At("HEAD"),cancellable=true)
    private static void expertpvp$armor(GuiGraphics g,Player player,int y,int rows,int rowHeight,int x,CallbackInfo ci){
        if(replacing("armor")&&player==Minecraft.getInstance().player)ci.cancel();
    }
    @Inject(method="renderEffects",at=@At("HEAD"),cancellable=true)
    private void expertpvp$effects(GuiGraphics g,DeltaTracker delta,CallbackInfo ci){if(replacing("effects"))ci.cancel();}
    @Inject(method="renderCrosshair",at=@At("HEAD"),cancellable=true)
    private void expertpvp$replaceCrosshair(GuiGraphics g,DeltaTracker delta,CallbackInfo ci){
        if(custom("crosshair"))ci.cancel();
    }
    @ModifyExpressionValue(method="renderCrosshair",at=@At(value="INVOKE",target="Lnet/minecraft/client/OptionInstance;get()Ljava/lang/Object;"))
    private Object expertpvp$independentCooldown(Object original){
        return custom("attack")?AttackIndicatorStatus.OFF:original;
    }
    @Unique private boolean expertpvp$foodScaled;
    @Unique private final int[] expertpvp$foodY=new int[10];

    @Inject(method="renderFood",at=@At("HEAD"),cancellable=true)
    private void expertpvp$beginNutrition(GuiGraphics g,Player player,int y,int right,CallbackInfo ci){
        var app=ExpertPvPClient.instance();
        var mc=Minecraft.getInstance();
        expertpvp$foodScaled=false;
        if(app==null||player!=mc.player||!NutritionHud.visible(player,app.config().get()))return;
        if(app.combatHud().owns(mc)){ci.cancel();return;}
        expertpvp$foodScaled=true;
        java.util.Arrays.fill(expertpvp$foodY,y);
        NutritionHud.pushSize(g,right,y);
    }

    @Inject(method="renderFood",at=@At(value="INVOKE",target=
        "Lnet/minecraft/client/gui/GuiGraphics;blitSprite(Lcom/mojang/blaze3d/pipeline/RenderPipeline;Lnet/minecraft/resources/Identifier;IIII)V",ordinal=0),require=0)
    private void expertpvp$captureFoodSlot(GuiGraphics g,Player player,int y,int right,CallbackInfo ci,
                                          @Local(index=7) int slot,@Local(index=8) int drawnY){
        if(expertpvp$foodScaled&&slot>=0&&slot<10)expertpvp$foodY[slot]=drawnY;
    }

    @Inject(method="renderFood",at=@At("RETURN"))
    private void expertpvp$nutrition(GuiGraphics g,Player player,int y,int right,CallbackInfo ci){
        if(!expertpvp$foodScaled)return;
        expertpvp$foodScaled=false;
        try {
            NutritionHud.renderOverlay(g,player,y,right,expertpvp$foodY,ExpertPvPClient.instance().config().get());
        } finally {
            g.pose().popMatrix();
        }
    }
}
