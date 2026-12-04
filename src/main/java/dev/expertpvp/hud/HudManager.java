package dev.expertpvp.hud;

import dev.expertpvp.awareness.CombatHudOverlay;
import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.core.*;
import dev.expertpvp.hud.widgets.*;
import dev.expertpvp.input.KeyStateTracker;
import dev.expertpvp.visual.AnimationEngine;
import dev.expertpvp.visual.ThemeManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ChatScreen;
import java.util.*;

public final class HudManager {
    public final ModuleRegistry registry = new ModuleRegistry();
    private final SafeLayout layout = new SafeLayout();
    public java.util.List<SafeLayout.Zone> safeZones() { return layout.zones(); }
    private static final class Motion { float scale = Float.NaN, fade; }
    private final Map<String, Motion> motions = new HashMap<>();
    private final int[] layers = new int[ClientConfig.WIDGETS.length];
    private final List<HudElement> ordered = new ArrayList<>();
    private long lastFrame;
    private long renderNanos, renderFrames;

    public HudManager() {
        registry.register(new KeystrokesWidget()); registry.register(new MetricWidget("cps"));
        registry.register(new ArmorWidget()); registry.register(new HealthWidget()); registry.register(new EffectsWidget());
        registry.register(new MetricWidget("ping")); registry.register(new MetricWidget("fps"));
        registry.register(new CrosshairWidget()); registry.register(new AttackWidget());
        registry.register(new MusicWidget());
        for (var e : registry.all()) motions.put(e.id(), new Motion());
        Arrays.fill(layers, Integer.MIN_VALUE);
    }
    public double averageRenderMicros() { return renderFrames == 0 ? 0 : renderNanos/(renderFrames*1000d); }
    public void resetMetrics() { renderNanos = renderFrames = 0; }
    public boolean isRendered(String id){return motions.get(id).fade>.02f;}
    public void resetMotion(){for(var motion:motions.values())motion.fade=0;}

    public List<HudElement> ordered(ClientConfig c) {
        boolean changed = false;
        for (int i = 0; i < layers.length; i++) {
            int layer = c.widgets.get(ClientConfig.WIDGETS[i]).layer;
            if (layers[i] != layer) { layers[i] = layer; changed = true; }
        }
        if (changed) {
            ordered.clear(); ordered.addAll(registry.all());
            ordered.sort(Comparator.comparingInt(e -> c.widgets.get(e.id()).layer));
        }
        return ordered;
    }

    public static boolean visible(Minecraft mc, ClientConfig.Widget w) {
        return w.enabled && (mc.screen == null || w.visibility == ClientConfig.Visibility.ALWAYS
            || (w.visibility == ClientConfig.Visibility.GAME_AND_CHAT && mc.screen instanceof ChatScreen));
    }
    public static boolean aimVisible(Minecraft mc) {
        return mc.player != null && !mc.player.isSpectator() && mc.options.getCameraType().isFirstPerson();
    }

    public HudLayout.Bounds bounds(HudElement e, ClientConfig c, ClientState s, int width, int height) {
        var w = c.widgets.get(e.id());
        return layout.get(e.id(),registry,c,s,width,height);
    }

    public void render(GuiGraphics g, Minecraft mc, ClientConfig c, ClientState state, KeyStateTracker keys, boolean preview) {
        long start = System.nanoTime();
        try(var appearance=ThemeManager.scope(c,preview?"hud_editor":"hud",null)){
        double dt = lastFrame == 0 ? .016 : (start-lastFrame)/1e9; lastFrame = start;
        if (!preview && (!state.present || mc.options.hideGui)) return;
        boolean animate = ThemeManager.animate(c);
        layout.prepare(registry,c,state,g.guiWidth(),g.guiHeight());
        for (HudElement e : ordered(c)) {
            var w = c.widgets.get(e.id());
            if(!preview&&CombatHudOverlay.carries(e.id())&&ExpertPvPClient.instance().combatHud().owns(mc))continue;
            boolean show = preview || (c.hudEnabled&&visible(mc, w));
            if (!preview && (e.id().equals("attack") || e.id().equals("crosshair"))) show &= aimVisible(mc);
            Motion motion = motions.get(e.id());
            float fade = AnimationEngine.approach(motion.fade, show ? 1 : 0, dt, .2, animate);
            if(!preview&&!show&&mc.screen!=null&&w.visibility==ClientConfig.Visibility.GAME)fade=0;
            motion.fade = fade;
            if (fade < .005) continue;
            float scale = Float.isNaN(motion.scale)?w.scale:AnimationEngine.approach(motion.scale, w.scale, dt, .18, animate);
            motion.scale = scale;
            var target = layout.resolved(e.id());
            // Anchored layout is cached. Scale interpolation is local and never delays dragging.
            var b = new HudLayout.Bounds(target.x(),target.y(),target.width(),target.height(),target.scale()*scale/w.scale);
            g.nextStratum();
            g.pose().pushMatrix(); g.pose().translate(b.x(), b.y()); g.pose().scale(b.scale(), b.scale());
            float opacity = w.opacity * fade * (preview && !w.enabled ? .35f : 1);
            try(var widgetAppearance=ThemeManager.scope(c,preview?"hud_editor":"hud","hud."+e.id())){e.render(new HudElement.Context(g, mc, c, w, state, keys, preview, dt, opacity));}
            g.pose().popMatrix();
        }
        renderNanos += System.nanoTime()-start; renderFrames++;
        }
    }
}
