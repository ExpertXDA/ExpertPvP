package dev.expertpvp.awareness;

import dev.expertpvp.visual.ThemeManager;

public final class AwarenessSettings {
    public enum Warning { HEALTH, HUNGER, DURABILITY }

    public static final class Alert {
        public boolean enabled = true, sound = true;
        public int threshold, color;
        public float glow = .65f, motion = .65f, volume = .48f;

        public Alert() { }
        public Alert(int threshold, int color) {
            this.threshold = threshold;
            this.color = color;
        }

        private void validate(Alert defaults, int maximum) {
            threshold = Math.clamp(threshold, 1, maximum);
            color &= 0xffffff;
            glow = fraction(glow, defaults.glow);
            motion = fraction(motion, defaults.motion);
            volume = fraction(volume, defaults.volume);
        }
    }

    public static final class Effects {
        public boolean enabled = true;
        public int seconds = 10, color = 0xff6479;
        public float intensity = .75f;
    }

    public static final class Tab {
        public boolean enabled = true, colored = true;
        public int[] stops = {50, 100, 150, 200};
        public int[] colors = {0x68deff, 0x99b7ff, 0xc091ff, 0xff6cb9};

        public int color(int ms) {
            if (!colored || ms < 0) return 0xffe1e6f0;
            for (int i = 1; i < 4; i++) {
                if (ms <= stops[i]) {
                    float phase = Math.clamp((ms-stops[i-1])/(float)(stops[i]-stops[i-1]), 0, 1);
                    return ThemeManager.mix(0xff000000|colors[i-1], 0xff000000|colors[i], phase);
                }
            }
            return 0xff000000|colors[3];
        }

        public void stop(int index, int value) {
            stops[index] = Math.clamp(value, index == 0 ? 0 : stops[index-1]+1,
                index == 3 ? 9999 : stops[index+1]-1);
        }
    }

    public static final class FoodStyle {
        public boolean customHunger = false, customHealth = false;
        public int hungerColor = 0xffbb78, saturationColor = 0x7be5ff,
            saturationPreviewColor = 0x7be5ff, healthColor = 0xe88cdb;
        public float hungerOpacity = .60f, currentSaturationOpacity = 1, saturationOpacity = .50f, healthOpacity = .47f;

        public int healthPreview(int fallback){
            return ThemeManager.alpha(customHealth ? 0xff000000|healthColor : fallback,healthOpacity);
        }

        private void validate(){
            hungerColor &= 0xffffff;
            saturationColor &= 0xffffff;
            saturationPreviewColor &= 0xffffff;
            healthColor &= 0xffffff;
            hungerOpacity = fraction(hungerOpacity,.60f);
            currentSaturationOpacity = fraction(currentSaturationOpacity,1);
            saturationOpacity = fraction(saturationOpacity,.50f);
            healthOpacity = fraction(healthOpacity,.47f);
        }
    }

    public Alert health = defaults(Warning.HEALTH), hunger = defaults(Warning.HUNGER),
        durability = defaults(Warning.DURABILITY);
    public Effects effects = new Effects();
    public Tab tab = new Tab();
    public boolean foodHud = true, foodTooltip = true, foodPreview = true;
    public FoodStyle foodStyle = new FoodStyle();

    public static Alert defaults(Warning warning) {
        return switch (warning) {
            case HEALTH -> new Alert(30, 0xff4d69);
            case HUNGER -> new Alert(6, 0x54aaff);
            case DURABILITY -> new Alert(15, 0xf369db);
        };
    }

    public Alert alert(Warning warning) {
        return switch (warning) {
            case HEALTH -> health;
            case HUNGER -> hunger;
            case DURABILITY -> durability;
        };
    }

    public void reset(Warning warning) {
        switch (warning) {
            case HEALTH -> health = defaults(warning);
            case HUNGER -> hunger = defaults(warning);
            case DURABILITY -> durability = defaults(warning);
        }
    }

    public void validate() {
        if (foodStyle == null) foodStyle = new FoodStyle();
        foodStyle.validate();
        for (Warning warning : Warning.values()) {
            if (alert(warning) == null) reset(warning);
            alert(warning).validate(defaults(warning), warning == Warning.HUNGER ? 20 : 100);
        }
        if (effects == null) effects = new Effects();
        effects.seconds = Math.clamp(effects.seconds, 1, 120);
        effects.color &= 0xffffff;
        effects.intensity = fraction(effects.intensity, .75f);
        if (tab == null) tab = new Tab();
        if (tab.colors == null || tab.colors.length != 4) tab.colors = new Tab().colors;
        if (tab.stops == null || tab.stops.length != 4) tab.stops = new Tab().stops;
        for (int i = 0; i < 4; i++) {
            tab.colors[i] &= 0xffffff;
            tab.stops[i] = Math.clamp(tab.stops[i], i == 0 ? 0 : tab.stops[i-1]+1, 9996+i);
        }
    }

    private static float fraction(float value, float fallback) {
        return Float.isFinite(value) ? Math.clamp(value, 0, 1) : fallback;
    }
}
