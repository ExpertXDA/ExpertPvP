package dev.expertpvp.awareness;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.mixin.ContainerBoundsAccessor;
import dev.expertpvp.mixin.FoodDataAccessor;
import dev.expertpvp.visual.ThemeManager;
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.consume_effects.ApplyStatusEffectsConsumeEffect;
import java.util.List;
import java.util.UUID;

/** Own food forecast based on vanilla data components and the local FoodData. */
public final class NutritionHud {
    public static final float SCALE=1.20f;
    private static final int SATURATION=0xff7be5ff, HEALING=0xfff293ac;
    private static final Identifier EMPTY=Identifier.withDefaultNamespace("hud/food_empty");
    private static final Identifier HALF=Identifier.withDefaultNamespace("hud/food_half");
    private static final Identifier FULL=Identifier.withDefaultNamespace("hud/food_full");
    private static final Identifier EMPTY_HUNGER=Identifier.withDefaultNamespace("hud/food_empty_hunger");
    private static final Identifier HALF_HUNGER=Identifier.withDefaultNamespace("hud/food_half_hunger");
    private static final Identifier FULL_HUNGER=Identifier.withDefaultNamespace("hud/food_full_hunger");
    private static final Identifier HEART_HALF=Identifier.withDefaultNamespace("hud/heart/half");
    private static final Identifier HEART_FULL=Identifier.withDefaultNamespace("hud/heart/full");

    // One-pixel contour around the vanilla drumstick, with the original interior visible.
    private static final int[] OUTLINE = {0b000001100,0b000010010,0b000100001,
        0b001000001,0b001000010,0b001000100,0b110111000,0b101000000,0b011000000};
    private static final int[] DRUMSTICK_MASK={0,0b000001100,0b000011110,0b000111110,
        0b000111100,0b000111000,0b010000000,0b10000000};
    private static final int[] DRUMSTICK_HALF={0,0b000001000,0b000011100,0b000111000,
        0b000111000,0b000110000,0b010000000,0b10000000};
    private static final int[] DRUMSTICK_REST={0,0b000000100,0b000000010,0b000000110,0b000000100,0b000001000};
    private static final int[] HEART_MASK={0,0b001101100,0b011111110,0b011111110,
        0b011111110,0b001111100,0b000111000,0b000010000};
    private record LocalFood(MinecraftServer server, UUID player, float exhaustion) { }
    private record Gain(int hunger,float saturation) { }
    private record Healing(long direct,int regeneration) {
        private static final Healing NONE=new Healing(0,0);
        Healing add(Holder<MobEffect> effect,int duration,int amplifier){
            int level=Math.clamp(amplifier,0,10);
            if(effect.equals(MobEffects.INSTANT_HEALTH))return new Healing(direct+(4L<<level),regeneration);
            if(effect.equals(MobEffects.REGENERATION)&&duration>0)
                return new Healing(direct,Math.max(regeneration,duration/Math.max(1,50>>level)));
            return this;
        }
        long amount(){return direct+regeneration;}
    }
    private record Recovery(Healing guaranteed,Healing possible) { }
    private static volatile LocalFood localFood;

    private NutritionHud() { }

    public static void register() {
        ItemTooltipCallback.EVENT.register((stack, context, type, lines) -> {
            var app=dev.expertpvp.core.ExpertPvPClient.instance();
            if (app==null || !app.config().get().awareness.foodTooltip) return;
            addTooltip(stack,lines);
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (!server.isSingleplayer()) return;
            var owner=server.getSingleplayerProfile();
            var player=owner==null?null:server.getPlayerList().getPlayer(owner.id());
            localFood=player==null?null:new LocalFood(server,player.getUUID(),((FoodDataAccessor)player.getFoodData()).expertpvp$exhaustion());
        });
    }

    public static void clear() { localFood=null; }
    private static String decimal(float value) { return String.format(java.util.Locale.ROOT,"%.1f",value); }
    private static void addTooltip(ItemStack stack,List<Component> lines){
        var food=stack.get(DataComponents.FOOD);
        if(food==null||!stack.has(DataComponents.CONSUMABLE))return;
        lines.add(Component.translatable("expertpvp.nutrition.tooltip",food.nutrition(),decimal(food.saturation())).withColor(SATURATION&0xffffff));
        var recovery=recovery(stack);
        var guaranteed=recovery.guaranteed();
        String hp=(guaranteed.regeneration()>0?"≈ +":"+")+guaranteed.amount();
        lines.add(Component.translatable("expertpvp.nutrition.health",hp).withColor(HEALING&0xffffff));
        long optional=recovery.possible().amount()-guaranteed.amount();
        if(optional>0)
            lines.add(Component.translatable("expertpvp.nutrition.chance",optional).withColor(HEALING&0xffffff));
    }

    private static Gain gain(Player player,FoodProperties food){
        var current=player.getFoodData();
        int hunger=(int)Math.min(20L-current.getFoodLevel(),food.nutrition());
        float saturation=Math.max(0,Math.min(food.saturation(),current.getFoodLevel()+hunger-current.getSaturationLevel()));
        return new Gain(hunger,saturation);
    }
    private static Float exhaustion(Player player) {
        var local=localFood;
        return local!=null && local.server()==Minecraft.getInstance().getSingleplayerServer() && local.player().equals(player.getUUID())
            ? local.exhaustion():null;
    }

    public static boolean visible(Player player, ClientConfig config) {
        return config.awareness.foodHud && player!=null && player.isAlive() && !player.isCreative() && !player.isSpectator();
    }

    private static ItemStack previewFood(Player player,ClientConfig config){
        if(!visible(player,config)||!config.awareness.foodPreview)return ItemStack.EMPTY;
        var screen=Minecraft.getInstance().screen;
        if(screen instanceof ContainerBoundsAccessor container){
            var slot=container.expertpvp$hoveredSlot();
            if(slot!=null&&edible(player,slot.getItem()))return slot.getItem();
        }
        if(edible(player,player.getUseItem()))return player.getUseItem();
        if(edible(player,player.getMainHandItem()))return player.getMainHandItem();
        if(edible(player,player.getOffhandItem()))return player.getOffhandItem();
        return ItemStack.EMPTY;
    }

    public static float healthGain(Player player,ClientConfig config){
        if(config.awareness.foodStyle.healthOpacity<=0||player==null||player.getHealth()>=player.getMaxHealth())return 0;
        var food=previewFood(player,config);
        if(food.isEmpty())return 0;
        return Math.min(recovery(food).guaranteed().amount(),player.getMaxHealth()-player.getHealth());
    }

    /** A normal heart fills from the left. Draw the extra half without covering the live half. */
    public static void renderHeartPreview(GuiGraphics g,int x,int y,int current,int predicted,AwarenessSettings.FoodStyle style,float opacity){
        if(predicted<=current||style.healthOpacity<=0)return;
        int color=ThemeManager.alpha(style.healthPreview(0xffffffff),opacity);
        if(style.customHealth){
            fillMask(g,x,y,HEART_MASK,current==1?0x1e0:predicted==1?0x1f:0x1ff,color);
            return;
        }
        if(current==1)g.enableScissor(x+5,y,x+9,y+9);
        try {
            g.blitSprite(RenderPipelines.GUI_TEXTURED,predicted>=2?HEART_FULL:HEART_HALF,x,y,9,9,color);
        } finally {
            if(current==1)g.disableScissor();
        }
    }

    /** Scale about the hotbar's right edge and leave a pixel of space above the experience bar. */
    public static void pushSize(GuiGraphics g, int right, int y) {
        g.pose().pushMatrix();
        g.pose().translate(right,y-1);
        g.pose().scale(SCALE,SCALE);
        g.pose().translate(-right,-y);
    }

    public static void renderShifted(GuiGraphics g, Player player, int y, int right, ClientConfig config) {
        if(!visible(player,config))return;
        int hunger=player.getFoodData().getFoodLevel();
        boolean hungry=player.hasEffect(MobEffects.HUNGER);
        pushSize(g,right,y);
        try {
            renderBase(g,y,right,hunger,hungry);
            renderOverlay(g,player,y,right,null,config);
        } finally {
            g.pose().popMatrix();
        }
    }

    public static void renderOverlay(GuiGraphics g, Player player, int y, int right, int[] slotY, ClientConfig config) {
        var foodData=player.getFoodData();
        int hunger=foodData.getFoodLevel();
        float saturation=Math.clamp(foodData.getSaturationLevel(),0,20);
        FoodProperties food=previewFood(player,config).get(DataComponents.FOOD);
        Gain gain=food==null?new Gain(0,0):gain(player,food);
        int after=hunger+gain.hunger();
        float afterSat=saturation+gain.saturation();
        Float effort=exhaustion(player);
        if(afterSat<=0&&after<=hunger&&(effort==null||effort<=0))return;

        g.nextStratum();
        try(var scope=ThemeManager.scope(config,"hud","nutrition")) {
            renderFoodForecast(g,y,right,slotY,hunger,after,saturation,afterSat,player.hasEffect(MobEffects.HUNGER),config.awareness.foodStyle);
            if(effort!=null&&effort>0){
                int ticks=Math.clamp(Math.round(effort*1.5f),1,6);
                g.fill(right+1,y+8-ticks,right+2,y+8,0xaddca378);
            }
        }
    }

    public static void renderSettingsSample(GuiGraphics g,int y,int right,ClientConfig config){
        renderBase(g,y,right,7,false);
        if(!config.awareness.foodHud)return;
        g.nextStratum();
        boolean preview=config.awareness.foodPreview;
        renderFoodForecast(g,y,right,null,7,preview?14:7,4,preview?10:4,false,config.awareness.foodStyle);
    }

    private static void renderBase(GuiGraphics g,int y,int right,int hunger,boolean hungry){
        for(int slot=0;slot<10;slot++){
            int x=right-9-slot*8;
            g.blitSprite(RenderPipelines.GUI_TEXTURED,hungry?EMPTY_HUNGER:EMPTY,x,y,9,9);
            int filled=hunger-slot*2;
            if(filled>0)g.blitSprite(RenderPipelines.GUI_TEXTURED,
                filled>=2?(hungry?FULL_HUNGER:FULL):(hungry?HALF_HUNGER:HALF),x,y,9,9);
        }
    }

    private static void renderFoodForecast(GuiGraphics g,int y,int right,int[] slotY,int hunger,int after,
                                           float saturation,float afterSat,boolean hungry,AwarenessSettings.FoodStyle style){
        if(style.hungerOpacity>0&&after>hunger){
            int color=ThemeManager.alpha(style.customHunger?0xff000000|style.hungerColor:0xffffffff,style.hungerOpacity);
            for(int slot=0;slot<10;slot++){
                int x=right-9-slot*8, drawnY=slotY==null?y:slotY[slot];
                int eaten=Math.clamp(hunger-slot*2,0,2), predicted=Math.clamp(after-slot*2,0,2);
                if(predicted>eaten){
                    if(style.customHunger){
                        int[] shape=eaten==1?DRUMSTICK_REST:predicted==1?DRUMSTICK_HALF:DRUMSTICK_MASK;
                        fillMask(g,x,drawnY,shape,0x1ff,color);
                        continue;
                    }
                    // With an already filled half, leave that half visible under the predicted gain.
                    if(eaten==1)g.enableScissor(x,drawnY,x+4,drawnY+9);
                    try {
                        g.blitSprite(RenderPipelines.GUI_TEXTURED,
                            predicted==2?(hungry?FULL_HUNGER:FULL):(hungry?HALF_HUNGER:HALF),x,drawnY,9,9,color);
                    } finally {
                        if(eaten==1)g.disableScissor();
                    }
                }
            }
        }
        if(afterSat<=0)return;
        g.nextStratum();
        int upcoming=ThemeManager.alpha(0xff000000|style.saturationPreviewColor,style.saturationOpacity);
        int active=ThemeManager.alpha(0xff000000|style.saturationColor,style.currentSaturationOpacity);
        for(int slot=0;slot<10;slot++){
            int x=right-9-slot*8, drawnY=slotY==null?y:slotY[slot];
            float current=Math.clamp((saturation-slot*2)/2,0,1);
            float future=Math.clamp((afterSat-slot*2)/2,0,1);
            if(style.saturationOpacity>0&&future>current)outline(g,x,drawnY,current,future,upcoming);
            if(style.currentSaturationOpacity>0&&current>0)outline(g,x,drawnY,0,current,active);
        }
    }

    private static void fillMask(GuiGraphics g,int x,int y,int[] rows,int columns,int color){
        for(int row=0;row<rows.length;row++){
            int bits=rows[row]&columns;
            while(bits!=0){
                int start=Integer.numberOfTrailingZeros(bits);
                int run=Integer.numberOfTrailingZeros(~(bits>>>start));
                g.fill(x+start,y+row,x+start+run,y+row+1,color);
                bits&=~(((1<<run)-1)<<start);
            }
        }
    }

    private static void outline(GuiGraphics g,int x,int y,float from,float to,int color) {
        float left=9-to*9,right=9-from*9;
        for(int row=0;row<OUTLINE.length;row++){
            int bits=OUTLINE[row];
            while(bits!=0){
                int column=Integer.numberOfTrailingZeros(bits);
                bits&=bits-1;
                float coverage=Math.max(0,Math.min(column+1,right)-Math.max(column,left));
                if(coverage>0)g.fill(x+column,y+row,x+column+1,y+row+1,ThemeManager.alpha(color,coverage));
            }
        }
    }

    private static boolean edible(Player player,ItemStack stack) {
        var food=stack.get(DataComponents.FOOD);
        return stack.has(DataComponents.CONSUMABLE)&&food!=null&&(food.canAlwaysEat()||player.getFoodData().needsFood());
    }
    private static Recovery recovery(ItemStack stack) {
        var consumable=stack.get(DataComponents.CONSUMABLE);
        Healing certain=Healing.NONE;
        var stew=stack.get(DataComponents.SUSPICIOUS_STEW_EFFECTS);
        if(stew!=null)for(var e:stew.effects())certain=certain.add(e.effect(),e.duration(),0);
        Healing possible=certain;
        for(var effect:consumable.onConsumeEffects()) {
            if(!(effect instanceof ApplyStatusEffectsConsumeEffect apply)||apply.probability()<=0)continue;
            for(var e:apply.effects()) {
                possible=possible.add(e.getEffect(),e.getDuration(),e.getAmplifier());
                if(apply.probability()>=1)certain=certain.add(e.getEffect(),e.getDuration(),e.getAmplifier());
            }
        }
        return new Recovery(certain,possible);
    }

}
