package dev.expertpvp.hud;

import dev.expertpvp.config.ClientConfig;

public final class HudLayout {
    private HudLayout() { }
    public record Bounds(float x, float y, float width, float height, float scale) {
        public boolean contains(double mx, double my) { return mx >= x && my >= y && mx < x + width && my < y + height; }
    }

    public static Bounds resolve(ClientConfig.Widget w, int sw, int sh, float width, float height, float scale) {
        float effective = Math.max(.05f, Math.min(scale, Math.min(sw / Math.max(1f, width), sh / Math.max(1f, height))));
        float bw = width * effective, bh = height * effective;
        float x = (float) (sw * (w.anchor.x + w.x) - bw * w.anchor.x);
        float y = (float) (sh * (w.anchor.y + w.y) - bh * w.anchor.y);
        if(w.dockToHotbar){x=sw/2f-113-bw;y=sh-bh-6;}
        return new Bounds(Math.clamp(x, 0, Math.max(0, sw - bw)), Math.clamp(y, 0, Math.max(0, sh - bh)), bw, bh, effective);
    }

    public static void place(ClientConfig.Widget w, float x, float y, int sw, int sh, float bw, float bh) {
        w.dockToHotbar=false;
        x = Math.clamp(x, 0, Math.max(0, sw - bw)); y = Math.clamp(y, 0, Math.max(0, sh - bh));
        w.x = (x + bw * w.anchor.x) / Math.max(1, sw) - w.anchor.x;
        w.y = (y + bh * w.anchor.y) / Math.max(1, sh) - w.anchor.y;
    }
}
