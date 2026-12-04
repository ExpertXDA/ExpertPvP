package dev.expertpvp.hud;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.core.ClientState;
import dev.expertpvp.input.KeyStateTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

public interface HudElement {
    String id();
    int width(ClientConfig config, ClientState state);
    int height(ClientConfig config, ClientState state);
    void render(Context context);

    record Context(GuiGraphics g, Minecraft mc, ClientConfig config, ClientConfig.Widget widget,
                   ClientState state, KeyStateTracker keys, boolean preview, double dt, float opacity) {
        public int color(int argb) { return dev.expertpvp.visual.ThemeManager.alpha(argb, opacity); }
        public boolean animate() { return dev.expertpvp.visual.ThemeManager.animate(config); }
        public long now() { return System.nanoTime(); }
        public void text(String text, int x, int y, int color) { g.drawString(mc.font, text, x, y, color(dev.expertpvp.visual.ThemeManager.textColor(color)), false); }
        public void centered(String text, int x, int y, int color) { text(text, x - mc.font.width(text)/2, y, color); }
        public void type(String text,float x,float y,float scale,int argb){
            g.pose().pushMatrix();g.pose().translate(x,y);g.pose().scale(scale,scale);
            g.drawString(mc.font,text,0,0,color(dev.expertpvp.visual.ThemeManager.textColor(argb)),true);g.pose().popMatrix();
        }
        public void panel(int w, int h) {
            dev.expertpvp.visual.GlassRenderer.panel(g, 0, 0, w, h,
                dev.expertpvp.visual.ThemeManager.theme(config, widget), opacity,
                config.accent, config.secondaryAccent, config.shadows);
            if(animate()&&config.effectIntensity>0&&dev.expertpvp.visual.ThemeManager.theme(config,widget)==ClientConfig.Theme.EXPERT_GLASS){
                float phase=(float)((Math.sin(now()/1e9*.55)+1)*.5);
                int marker=7+Math.round(Math.max(0,w-23)*phase);
                g.fill(marker,1,Math.min(w-7,marker+9),2,color(dev.expertpvp.visual.ThemeManager.alpha(0xB0ECF8FF,config.effectIntensity*.35f)));
            }
        }
    }
}
