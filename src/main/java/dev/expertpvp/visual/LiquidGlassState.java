package dev.expertpvp.visual;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.render.state.GuiElementRenderState;
import org.joml.Matrix3x2f;

public record LiquidGlassState(Matrix3x2f pose,int width,int height,int color,int phase,int intensity,
                               TextureSetup textureSetup,ScreenRectangle bounds,ScreenRectangle scissorArea) implements GuiElementRenderState {
    public LiquidGlassState(Matrix3x2f pose,int width,int height,int color,int phase,int intensity,TextureSetup textureSetup,ScreenRectangle bounds){this(pose,width,height,color,phase,intensity,textureSetup,bounds,null);}
    public LiquidGlassState{bounds=GuiScissor.bounds(bounds,scissorArea);}
    @Override public RenderPipeline pipeline(){return LiquidGlass.PIPELINE;}
    private void vertex(VertexConsumer v,int x,int y){
        v.addVertexWith2DPose(pose,x,y).setColor(color).setUv(x/(float)width,y/(float)height).setUv1(phase,intensity).setUv2(width,height);
    }
    @Override public void buildVertices(VertexConsumer v){vertex(v,-5,-4);vertex(v,-5,height+8);vertex(v,width+5,height+8);vertex(v,width+5,-4);}
}
