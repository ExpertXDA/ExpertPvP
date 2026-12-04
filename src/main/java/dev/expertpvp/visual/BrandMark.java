package dev.expertpvp.visual;

import com.google.gson.JsonParser;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.expertpvp.mixin.GuiGraphicsAccessor;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.render.state.GuiElementRenderState;
import net.minecraft.client.renderer.RenderPipelines;
import org.joml.Matrix3x2f;
import java.io.*;
import java.nio.charset.StandardCharsets;

/** Original reference-inspired emblem, drawn as vector triangles, never as the supplied bitmap. */
public final class BrandMark {
    private record Mesh(float[] xy,int[] colors){ }
    private static final Mesh FULL,COMPACT;
    static{
        try(var stream=BrandMark.class.getResourceAsStream("/assets/expertpvp/brand/mark.json")){
            if(stream==null)throw new IOException("Missing procedural brand geometry");
            var root=JsonParser.parseReader(new InputStreamReader(stream,StandardCharsets.UTF_8)).getAsJsonObject();
            FULL=read(root.getAsJsonArray("triangles"));COMPACT=read(root.getAsJsonArray("compact"));
        }catch(IOException ex){throw new ExceptionInInitializerError(ex);}
    }
    private static Mesh read(com.google.gson.JsonArray triangles){
        float[] xy=new float[triangles.size()*6];int[] colors=new int[triangles.size()];int index=0;
        for(var element:triangles){var triangle=element.getAsJsonObject();var points=triangle.getAsJsonArray("xy");
            for(int i=0;i<6;i++)xy[index*6+i]=points.get(i).getAsFloat();
            colors[index]=(int)Long.parseLong(triangle.get("argb").getAsString(),16);index++;
        }
        return new Mesh(xy,colors);
    }
    private BrandMark(){ }
    public static void draw(GuiGraphics g,float x,float y,float size,float opacity){
        var pose=new Matrix3x2f(g.pose()).translate(x,y).scale(size/128f);
        var bounds=new ScreenRectangle(-8,-8,144,144).transformMaxBounds(pose);
        ((GuiGraphicsAccessor)g).expertpvp$renderState().submitGuiElement(new State(size<18?COMPACT:FULL,pose,opacity,bounds));
    }
    private record State(Mesh mesh,Matrix3x2f pose,float opacity,ScreenRectangle bounds) implements GuiElementRenderState{
        @Override public RenderPipeline pipeline(){return RenderPipelines.GUI;}
        @Override public TextureSetup textureSetup(){return TextureSetup.noTexture();}
        @Override public ScreenRectangle scissorArea(){return null;}
        @Override public void buildVertices(VertexConsumer v){
            for(int i=0;i<mesh.colors.length;i++){
                int p=i*6,color=ThemeManager.alpha(mesh.colors[i],opacity);
                v.addVertexWith2DPose(pose,mesh.xy[p],mesh.xy[p+1]).setColor(color);
                v.addVertexWith2DPose(pose,mesh.xy[p+4],mesh.xy[p+5]).setColor(color);
                v.addVertexWith2DPose(pose,mesh.xy[p+2],mesh.xy[p+3]).setColor(color);
                v.addVertexWith2DPose(pose,mesh.xy[p+2],mesh.xy[p+3]).setColor(color);
            }
        }
    }
}
