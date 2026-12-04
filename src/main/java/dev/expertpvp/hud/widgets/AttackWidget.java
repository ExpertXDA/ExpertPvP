package dev.expertpvp.hud.widgets;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.appearance.AppearanceState.Token;
import dev.expertpvp.visual.AnimationEngine;
import dev.expertpvp.visual.ThemeManager;
import dev.expertpvp.core.ClientState;
import dev.expertpvp.hud.HudElement;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.EntityHitResult;

public final class AttackWidget implements HudElement {
    private static final int WIDTH=16, HEIGHT=4;
    private static final int CHARGED_COLOR=0xffb478ff, TARGET_COLOR=0xffff79c5;
    private static final double COLOR_TRANSITION_SECONDS=.12;
    private final AnimationEngine.Channel chargeFade=new AnimationEngine.Channel();
    private final AnimationEngine.Channel targetFade=new AnimationEngine.Channel();

    public String id() { return "attack"; }
    public int width(ClientConfig c, ClientState s) { return WIDTH; }
    public int height(ClientConfig c, ClientState s) { return HEIGHT; }
    public void render(Context r) {
        var player=r.mc().player;
        float value=r.preview()?.65f:Math.clamp(player==null?r.state().attack:player.getAttackStrengthScale(0),0,1);
        int color=ThemeManager.color(Token.ACCENT1,0xff000000|r.config().accent);
        if(!r.preview()){
            boolean charged=value>=1;
            boolean onTarget=charged&&r.mc().screen==null
                &&r.mc().hitResult instanceof EntityHitResult hit&&hit.getEntity() instanceof Player target
                &&target!=player&&target.isAlive()&&!target.isSpectator();
            long now=r.now();
            boolean animate=r.animate();
            float chargedMix=chargeFade.update(charged?1:0,now,COLOR_TRANSITION_SECONDS,animate);
            float targetMix=targetFade.update(onTarget?1:0,now,COLOR_TRANSITION_SECONDS,animate);
            color=ThemeManager.mix(ThemeManager.mix(color,CHARGED_COLOR,chargedMix),TARGET_COLOR,targetMix);
        }
        r.g().fill(0,0,WIDTH,HEIGHT,r.color(0xb5100d1b));
        int filled=Math.round(WIDTH*value);
        if(filled>0){
            r.g().fill(0,0,filled,HEIGHT,r.color(color));
            r.g().fill(0,0,filled,1,r.color(ThemeManager.mix(color,0xffffffff,.28f)));
        }
    }
}
