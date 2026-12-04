package dev.expertpvp.visual;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.render.state.GuiElementRenderState;
import net.minecraft.client.renderer.RenderPipelines;
import org.joml.Matrix3x2f;

/** One vanilla GUI submission for cached layered glass geometry. No custom GPU pass. */
public record GlassMeshState(GlassRenderer.Mesh mesh,Matrix3x2f pose,float opacity,int tint,ScreenRectangle bounds,ScreenRectangle scissorArea) implements GuiElementRenderState {
    public GlassMeshState(GlassRenderer.Mesh mesh,Matrix3x2f pose,float opacity,int tint,ScreenRectangle bounds){this(mesh,pose,opacity,tint,bounds,null);}
    public GlassMeshState{bounds=GuiScissor.bounds(bounds,scissorArea);}
    @Override public RenderPipeline pipeline(){return RenderPipelines.GUI;}
    @Override public TextureSetup textureSetup(){return TextureSetup.noTexture();}
    @Override public void buildVertices(VertexConsumer consumer){
        for(var q:mesh.quads()){
            int top=ThemeManager.alpha(tint==0?q.top():tint,opacity),bottom=ThemeManager.alpha(tint==0?q.bottom():tint,opacity);
            consumer.addVertexWith2DPose(pose,q.x0(),q.y0()).setColor(top);
            consumer.addVertexWith2DPose(pose,q.x0(),q.y1()).setColor(bottom);
            consumer.addVertexWith2DPose(pose,q.x1(),q.y1()).setColor(bottom);
            consumer.addVertexWith2DPose(pose,q.x1(),q.y0()).setColor(top);
        }
    }
}
