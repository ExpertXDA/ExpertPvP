package dev.expertpvp.hud.widgets;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.appearance.AppearanceState.Token;
import dev.expertpvp.visual.ThemeManager;
import dev.expertpvp.core.ClientState;
import dev.expertpvp.hud.HudElement;

public final class CrosshairWidget implements HudElement {
    private static final int[][][] CIRCLES = new int[41][][];
    static {
        for (int r = 1; r < CIRCLES.length; r++) {
            CIRCLES[r] = new int[64][2];
            for (int i = 0; i < 64; i++) {
                CIRCLES[r][i][0] = (int)Math.round(Math.cos(i*Math.PI/32)*r);
                CIRCLES[r][i][1] = (int)Math.round(Math.sin(i*Math.PI/32)*r);
            }
        }
    }
    public String id() { return "crosshair"; }
    public int width(ClientConfig c, ClientState s) { return (c.crosshairSize+c.crosshairGap)*2+c.crosshairThickness+2; }
    public int height(ClientConfig c, ClientState s) { return width(c,s); }
    public void render(Context r) {
        var c = r.config();
        int center = width(c,r.state())/2, size = c.crosshairSize, gap = c.crosshairGap, t = c.crosshairThickness;
        int color = r.color(ThemeManager.color(Token.ACCENT1,0xFF000000 | c.crosshairColor)), start = center-t/2;
        switch (c.crosshairShape) {
            case CROSS, BRACKETS -> {
                r.g().fill(center-gap-size, start, center-gap, start+t, color);
                r.g().fill(center+gap+t, start, center+gap+size+t, start+t, color);
                r.g().fill(start, center-gap-size, start+t, center-gap, color);
                r.g().fill(start, center+gap+t, start+t, center+gap+size+t, color);
                if (c.crosshairShape == ClientConfig.Shape.BRACKETS) {
                    r.g().fill(center-gap-size, center-size/2, center-gap-size+t, center+size/2+t, color);
                    r.g().fill(center+gap+size, center-size/2, center+gap+size+t, center+size/2+t, color);
                }
            }
            case CIRCLE -> {
                for (int[] p : CIRCLES[Math.min(40, size+gap)]) r.g().fill(center+p[0], center+p[1], center+p[0]+t, center+p[1]+t, color);
            }
            case DOT -> { }
        }
        if (c.crosshairDot || c.crosshairShape == ClientConfig.Shape.DOT) r.g().fill(start, start, start+t, start+t, color);
    }
}
