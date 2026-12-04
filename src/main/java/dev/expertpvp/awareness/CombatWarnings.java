package dev.expertpvp.awareness;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.core.ClientState;
import dev.expertpvp.duel.IndependentNotificationAudio;
import dev.expertpvp.visual.AnimationEngine;
import dev.expertpvp.visual.ThemeManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.Identifier;
import java.util.ArrayDeque;
import static dev.expertpvp.awareness.AwarenessSettings.Warning;

/** Client-owned conditions; their visual lifetime follows the condition, not the sound. */
public final class CombatWarnings {
    private static final Warning[] TYPES = Warning.values();
    private final boolean[] active = new boolean[TYPES.length];
    private final float[] amount = new float[TYPES.length];
    private final ArrayDeque<Warning> pending = new ArrayDeque<>(TYPES.length);
    private final long[] onset = new long[TYPES.length];
    private final float[] entrance = new float[TYPES.length];
    private long lastFrame, nextSound;
    private Object level, player;

    public void tick(Minecraft mc, ClientState state, ClientConfig config, boolean duelPulse) {
        if (mc.level != level || mc.player != player) {
            clear();
            level = mc.level;
            player = mc.player;
        }
        if (!state.present || mc.player == null || !mc.player.isAlive() || mc.player.isSpectator() || mc.player.isCreative()) {
            clear();
            return;
        }
        for (Warning kind : TYPES) {
            var settings = config.awareness.alert(kind);
            int index = kind.ordinal();
            boolean low = settings.enabled && switch (kind) {
                case HEALTH -> state.health <= state.maxHealth * settings.threshold / 100f;
                case HUNGER -> state.hunger <= settings.threshold;
                case DURABILITY -> state.lowestDurability <= settings.threshold / 100f;
            };
            if (low && !active[index] && settings.sound && settings.volume > 0) {
                pending.remove(kind);
                pending.addLast(kind);
            }
            if (!low || !settings.sound) pending.remove(kind);
            if (low && !active[index]) onset[index]=System.nanoTime();
            active[index] = low;
        }
        long now = System.nanoTime();
        if (!duelPulse && !pending.isEmpty() && now >= nextSound && !audioBusy()) {
            var settings = config.awareness.alert(pending.peekFirst());
            play(mc, pending.removeFirst(), settings.volume);
            nextSound = now + 400_000_000L;
        }
    }

    private static boolean audioBusy() {
        var stage = IndependentNotificationAudio.latestOutputDiagnostic().stage();
        return stage.equals("QUEUED") || stage.equals("STARTED");
    }

    public static void play(Minecraft mc, Warning kind, float volume) {
        if (volume <= 0) return;
        String name = kind.name().toLowerCase(java.util.Locale.ROOT);
        mc.getResourceManager().getResource(Identifier.fromNamespaceAndPath("expertpvp","sounds/warning_"+name+".ogg"))
            .ifPresent(resource -> IndependentNotificationAudio.play(resource, 1, volume, status -> {}));
    }

    public void clear() {
        java.util.Arrays.fill(active, false);
        java.util.Arrays.fill(amount, 0);
        java.util.Arrays.fill(onset,0);
        pending.clear();
        lastFrame = nextSound = 0;
        level = player = null;
    }

    public void render(GuiGraphics g, ClientConfig config, boolean duelPulse, int previewMask) {
        if (previewMask < 0 && !active[0] && !active[1] && !active[2]
            && amount[0]<.002f && amount[1]<.002f && amount[2]<.002f) {
            lastFrame=0;
            return;
        }
        long now = System.nanoTime();
        float dt = lastFrame == 0 ? .016f : Math.clamp((now-lastFrame)/1e9f, 0, .1f);
        lastFrame = now;
        try(var scope=ThemeManager.scope(config,"notification","awareness")) {
            boolean moving = ThemeManager.animate(config);
            for (Warning kind : TYPES) {
                int index = kind.ordinal();
                boolean on = previewMask < 0 ? active[index] : (previewMask & (1 << index)) != 0;
                if(previewMask>=0 && on && amount[index]<.002f)onset[index]=now;
                amount[index] = AnimationEngine.approach(amount[index], on ? 1 : 0, dt, on ? .19f : .30f, moving);
                entrance[index] = !moving||!on?0:Math.max(0,1-(now-onset[index])/420_000_000f);
            }
            if (amount[0] < .002f && amount[1] < .002f && amount[2] < .002f) return;
            WarningEdges.draw(g, config, amount, entrance, moving ? (now%12_000_000_000L)/1e9f : 0, moving, duelPulse);
        }
    }
}
