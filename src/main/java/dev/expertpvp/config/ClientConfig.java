package dev.expertpvp.config;

import java.util.LinkedHashMap;
import java.util.Map;

/** Plain data: safe to validate and test without starting Minecraft. */
public final class ClientConfig {
    public static final int SCHEMA = 2;
    public static final String[] WIDGETS = {"keystrokes", "cps", "armor", "health", "effects", "ping", "fps", "crosshair", "attack", "music"};
    public enum Theme { EXPERT_GLASS, MINIMAL, CLASSIC }
    public enum Visibility { GAME, GAME_AND_CHAT, ALWAYS }
    public enum HealthStyle { NUMBER, BAR, HEARTS, COMBINED }
    public enum Durability { REMAINING_MAX, REMAINING, PERCENT }
    public enum Shape { CROSS, DOT, CIRCLE, BRACKETS }
    public enum Sound { CHIME, BELL, PLING, SOFT_PING, GLASS_CALL, READY_SWEEP, LOW_PULSE, ARENA_STRIKE, BATTLE_DRUM, ENERGY_SURGE, ROUND_FANFARE }
    public enum Anchor {
        TOP_LEFT(0, 0), TOP_CENTER(.5f, 0), TOP_RIGHT(1, 0),
        LEFT(0, .5f), CENTER(.5f, .5f), RIGHT(1, .5f),
        BOTTOM_LEFT(0, 1), BOTTOM_CENTER(.5f, 1), BOTTOM_RIGHT(1, 1);
        public final float x, y;
        Anchor(float x, float y) { this.x = x; this.y = y; }
    }

    public int schemaVersion = SCHEMA;
    public boolean musicEnabled = true;
    public boolean hudEnabled = true;
    public boolean animations = true;
    public boolean reducedMotion = false;
    public boolean shadows = true;
    public boolean liquidGlass = true;
    public int glassRefreshRate = 120;
    public float effectIntensity = .75f;
    public boolean hideVanillaHealth = true;
    public boolean hideVanillaArmor = true;
    public boolean hideVanillaEffects = true;
    public boolean safeZones = true;
    public boolean avoidOverlap = true;
    public boolean compactMetrics = true;
    public boolean compactKeys = false;
    public boolean standardKeyLabels = true;
    public Theme theme = Theme.EXPERT_GLASS;
    public int accent = 0x71D9FF;
    public int secondaryAccent = 0xED93DF;
    public int grid = 8;
    public boolean snapToGrid = true;
    public boolean guides = true;
    public int keySize = 20;
    public int keyGap = 3;
    public boolean keyGlow = true;
    public double cpsWindow = 1;
    public boolean combinedCps = false;
    public Durability durability = Durability.REMAINING_MAX;
    public HealthStyle healthStyle = HealthStyle.COMBINED;
    public boolean effectNames = true;
    public boolean effectsHorizontal = false;
    public boolean smoothFps = true;
    public int refreshMillis = 250;
    public Shape crosshairShape = Shape.CROSS;
    public int crosshairSize = 5;
    public int crosshairThickness = 1;
    public int crosshairGap = 3;
    public int crosshairColor = 0xF1F4FF;
    public boolean crosshairDot = true;
    public boolean duelEnabled = true;
    public float duelVolume = .8f;
    public Sound duelSound = Sound.CHIME;
    public String duelProfile = "pvplegacy";
    public Map<String, Widget> widgets = defaults();

    public static final class Widget {
        public boolean enabled = true;
        public boolean dockToHotbar;
        public Anchor anchor = Anchor.TOP_LEFT;
        public double x, y;
        public float scale = 1;
        public float opacity = .94f;
        public int layer;
        public Visibility visibility = Visibility.GAME;
        /** Null means inherit global theme. */
        public Theme theme;

        public Widget() { }
        Widget(Anchor anchor, double x, double y, int layer) {
            this.anchor = anchor; this.x = x; this.y = y; this.layer = layer;
        }
    }

    public static Map<String, Widget> defaults() {
        Map<String, Widget> map = new LinkedHashMap<>();
        map.put("keystrokes", new Widget(Anchor.TOP_LEFT, .025, .21, 0));
        map.put("cps", new Widget(Anchor.TOP_LEFT, .025, .635, 1));
        map.put("armor", new Widget(Anchor.BOTTOM_RIGHT, -.025, -.13, 2));
        map.put("health", new Widget(Anchor.BOTTOM_CENTER, 0, -.12, 3));
        map.get("health").scale = .82f;
        map.put("effects", new Widget(Anchor.TOP_RIGHT, -.025, .21, 4));
        map.put("ping", new Widget(Anchor.TOP_RIGHT, -.025, .025, 5));
        map.put("fps", new Widget(Anchor.TOP_LEFT, .025, .025, 6));
        map.put("crosshair", new Widget(Anchor.CENTER, 0, 0, 7));
        map.put("attack", new Widget(Anchor.CENTER, 0, .065, 8));
        map.put("music", new Widget(Anchor.BOTTOM_CENTER, -.32, -.025, 9));
        map.get("music").scale=.8f;
        map.get("music").dockToHotbar=true;
        return map;
    }

    public dev.expertpvp.awareness.AwarenessSettings awareness = new dev.expertpvp.awareness.AwarenessSettings();

    public void validate() {
        if (awareness == null) awareness = new dev.expertpvp.awareness.AwarenessSettings();
        awareness.validate();
        schemaVersion = SCHEMA;
        if (theme == null) theme = Theme.EXPERT_GLASS;
        if (healthStyle == null) healthStyle = HealthStyle.COMBINED;
        if (durability == null) durability = Durability.REMAINING_MAX;
        if (crosshairShape == null) crosshairShape = Shape.CROSS;
        if (duelSound == null) duelSound = Sound.CHIME;
        if (!"pvplegacy".equals(duelProfile) && !"generic".equals(duelProfile)) duelProfile = "pvplegacy";
        accent &= 0xFFFFFF; secondaryAccent &= 0xFFFFFF; crosshairColor &= 0xFFFFFF;
        grid = Math.clamp(grid, 2, 32);
        keySize = Math.clamp(keySize, 16, 40);
        keyGap = Math.clamp(keyGap, 1, 10);
        cpsWindow = finite(cpsWindow, .25, 5, 1);
        refreshMillis = Math.clamp(refreshMillis, 100, 2000);
        glassRefreshRate = Math.clamp(glassRefreshRate,30,240);
        crosshairSize = Math.clamp(crosshairSize, 1, 20);
        crosshairThickness = Math.clamp(crosshairThickness, 1, 6);
        crosshairGap = Math.clamp(crosshairGap, 0, 20);
        duelVolume = (float) finite(duelVolume, 0, 1, .8);
        effectIntensity = (float) finite(effectIntensity, 0, 1, .75);
        Map<String, Widget> clean = defaults();
        if (widgets != null) for (String id : WIDGETS) {
            Widget w = widgets.get(id);
            if (w == null) continue;
            if (w.anchor == null) w.anchor = clean.get(id).anchor;
            if (w.visibility == null) w.visibility = Visibility.GAME;
            w.x = finite(w.x, -1, 1, 0); w.y = finite(w.y, -1, 1, 0);
            w.scale = (float) finite(w.scale, .5, 3, 1);
            w.opacity = (float) finite(w.opacity, .1, 1, .94);
            w.layer = Math.clamp(w.layer, -100, 100);
            clean.put(id, w);
        }
        widgets = clean;
    }

    private static double finite(double v, double min, double max, double fallback) {
        return Double.isFinite(v) ? Math.max(min, Math.min(max, v)) : fallback;
    }

    public static ClientConfig preset(Theme theme) {
        ClientConfig c = new ClientConfig(); c.theme = theme;
        if (theme == Theme.MINIMAL) {
            c.animations = false; c.shadows = false;
            c.widgets.get("keystrokes").enabled = false;
            c.widgets.get("cps").enabled = false;
            c.healthStyle = HealthStyle.NUMBER;
        } else if (theme == Theme.CLASSIC) {
            c.shadows = false; c.keyGlow = false;
            c.healthStyle = HealthStyle.HEARTS;
            c.widgets.values().forEach(w -> w.scale *= .85f);
        }
        return c;
    }
}
