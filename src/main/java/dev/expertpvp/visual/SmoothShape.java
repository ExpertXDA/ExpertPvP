package dev.expertpvp.visual;

import com.mojang.blaze3d.pipeline.*;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.vertex.*;
import dev.expertpvp.mixin.*;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.render.state.GuiElementRenderState;
import net.minecraft.resources.Identifier;
import org.joml.Matrix3x2f;

/** Analytic rounded shapes with derivative antialiasing at the actual framebuffer scale. */
public final class SmoothShape {
    private static final RenderPipeline PIPELINE=RenderPipelinesAccessor.expertpvp$register(RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("expertpvp","pipeline/smooth_shape"))
            .withVertexShader(Identifier.fromNamespaceAndPath("expertpvp","core/smooth_shape"))
            .withFragmentShader(Identifier.fromNamespaceAndPath("expertpvp","core/smooth_shape"))
            .withUniform("DynamicTransforms",UniformType.UNIFORM_BUFFER).withUniform("Projection",UniformType.UNIFORM_BUFFER)
            .withVertexFormat(LiquidGlass.FORMAT,VertexFormat.Mode.QUADS).withBlend(BlendFunction.TRANSLUCENT)
            .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST).withDepthWrite(false).withCull(false).build());
    private SmoothShape(){ }
    public static void draw(GuiGraphics g,float x,float y,int w,int h,int radius,int top,int bottom){
        if(w<=0||h<=0||((top|bottom)>>>24)==0)return;
        radius=ThemeManager.radius(radius);
        var pose=new Matrix3x2f(g.pose()).translate(x,y);
        ((GuiGraphicsAccessor)g).expertpvp$renderState().submitGuiElement(new Shape(pose,w,h,Math.min(radius,Math.min(w,h)/2),top,bottom,GuiScissor.capture(g)));
    }
    private record Shape(Matrix3x2f pose,int w,int h,int radius,int top,int bottom,ScreenRectangle scissorArea) implements GuiElementRenderState {
        @Override public RenderPipeline pipeline(){return PIPELINE;}
        @Override public TextureSetup textureSetup(){return TextureSetup.noTexture();}
        @Override public ScreenRectangle bounds(){return GuiScissor.bounds(new ScreenRectangle(-1,-1,w+2,h+2).transformMaxBounds(pose),scissorArea);}
        private void vertex(VertexConsumer v,float x,float y,int color){
            v.addVertexWith2DPose(pose,x,y).setColor(color).setUv(x,y).setUv1(radius,0).setUv2(w,h);
        }
        @Override public void buildVertices(VertexConsumer v){
            vertex(v,-1,-1,top);vertex(v,-1,h+1,bottom);vertex(v,w+1,h+1,bottom);vertex(v,w+1,-1,top);
        }
    }
}
