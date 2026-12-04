package dev.expertpvp.awareness;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.mixin.GuiGraphicsAccessor;
import dev.expertpvp.visual.ThemeManager;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.render.state.GuiElementRenderState;
import net.minecraft.client.renderer.RenderPipelines;
import org.joml.Matrix3x2f;

/** Narrow, softly tapered gradients. Each condition owns a separate portion of the perimeter. */
final class WarningEdges {
    private WarningEdges() { }
    static void draw(GuiGraphics g, ClientConfig config, float[] amount, float[] entrance, float time, boolean moving, boolean duelPulse) {
        var a = config.awareness;
        float scale = duelPulse ? .62f : 1;
        g.nextStratum();
        ((GuiGraphicsAccessor)g).expertpvp$renderState().submitGuiElement(new Edges(
            new Matrix3x2f(g.pose()), g.guiWidth(), g.guiHeight(), time,
            a.health.color, a.hunger.color, a.durability.color,
            amount[0]*a.health.glow*scale, amount[1]*a.hunger.glow*scale, amount[2]*a.durability.glow*scale,
            moving?a.health.motion:0, moving?a.hunger.motion:0, moving?a.durability.motion:0, entrance[0],entrance[1],entrance[2]));
    }

    private record Edges(Matrix3x2f pose, int width, int height, float time,
                         int health, int hunger, int durability, float hp, float food, float gear,
                         float hpMotion, float foodMotion, float gearMotion,float hpEnter,float foodEnter,float gearEnter) implements GuiElementRenderState {
        public RenderPipeline pipeline() { return RenderPipelines.GUI; }
        public TextureSetup textureSetup() { return TextureSetup.noTexture(); }
        public ScreenRectangle scissorArea() { return null; }
        public ScreenRectangle bounds() { return new ScreenRectangle(0,0,width,height).transformMaxBounds(pose); }

        public void buildVertices(VertexConsumer vertices) {
            edge(vertices,0,health,hp,hpMotion,hpEnter);
            edge(vertices,1,hunger,food,foodMotion,foodEnter);
            edge(vertices,3,durability,gear,gearMotion,gearEnter);
        }

        private void edge(VertexConsumer v, int side, int rgb, float opacity, float motion, float entry) {
            if (opacity < .002f) return;
            boolean healthEdge=side==0;
            float band=Math.min(width,height)*(healthEdge?.135f:.095f), length=healthEdge?width:height;
            float edgeGlow=healthEdge?.69f:.34f, rayGlow=healthEdge?.78f:.38f;
            for (int i = 0; i < 16; i++) {
                float a = i/16f, b = (i+1)/16f;
                quad(v,side,length*a,length*b,0,band,ink(rgb,opacity*edgeGlow*fade(a)),ink(rgb,opacity*edgeGlow*fade(b)),rgb,rgb);
            }
            for (int ray = 0; ray < 9; ray++) {
                float a = .09f+ray*.102f;
                float phase = (float)Math.sin(time*(1.3f+ray*.11f)+ray*2.17f);
                float reach = band*(.70f+.38f*(phase*.5f+.5f)*motion+.8f*entry*motion);
                float center = length*(a+phase*.012f*motion);
                float spread = band*(.05f+ray%3*.033f);
                int tip = rgb, base = ink(ThemeManager.mix(0xff000000|rgb,0xffffffff,.34f), opacity*rayGlow*fade(a)*(1+phase*.22f*motion));
                point(v,side,center-spread,0,rgb);
                point(v,side,center-spread*.18f,reach,tip);
                point(v,side,center+spread*.18f,reach,tip);
                point(v,side,center+spread,0,base);
            }
        }

        private void quad(VertexConsumer v,int side,float a,float b,float y,float z,int ca,int cb,int cc,int cd) {
            point(v,side,a,y,ca);
            point(v,side,a,z,cd);
            point(v,side,b,z,cc);
            point(v,side,b,y,cb);
        }

        private void point(VertexConsumer v,int side,float along,float inset,int color) {
            float x = switch(side) {case 0 -> along; case 1 -> width-inset; default -> inset;};
            float y = switch(side) {case 0 -> inset; case 1 -> along; default -> height-along;};
            v.addVertexWith2DPose(pose,x,y).setColor(color);
        }

        private static float fade(float t) { return (float)Math.sin(Math.PI*t); }
        private static int ink(int rgb,float alpha) { return (Math.clamp(Math.round(alpha*255),0,255)<<24)|(rgb&0xffffff); }
    }
}
