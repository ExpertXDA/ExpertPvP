package dev.expertpvp.visual;

import com.mojang.blaze3d.pipeline.*;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.*;
import com.mojang.blaze3d.vertex.*;
import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.core.ExpertPvPClient;
import dev.expertpvp.mixin.*;
import dev.expertpvp.screens.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.resources.Identifier;
import org.joml.Matrix3x2f;
import java.util.OptionalInt;

/** Live optical material. One 1/9-resolution scene capture, local scatter/refraction per panel. */
public final class LiquidGlass {
    public static final VertexFormat FORMAT=VertexFormat.builder().add("Position",VertexFormatElement.POSITION)
        .add("Color",VertexFormatElement.COLOR).add("UV0",VertexFormatElement.UV0)
        .add("UV1",VertexFormatElement.UV1).add("UV2",VertexFormatElement.UV2).build();
    public static final RenderPipeline PIPELINE=RenderPipelinesAccessor.expertpvp$register(RenderPipeline.builder()
        .withLocation(Identifier.fromNamespaceAndPath("expertpvp","pipeline/liquid_glass"))
        .withVertexShader(Identifier.fromNamespaceAndPath("expertpvp","core/liquid_glass"))
        .withFragmentShader(Identifier.fromNamespaceAndPath("expertpvp","core/liquid_glass"))
        .withUniform("DynamicTransforms",UniformType.UNIFORM_BUFFER).withUniform("Projection",UniformType.UNIFORM_BUFFER)
        .withSampler("Sampler0").withVertexFormat(FORMAT,VertexFormat.Mode.QUADS)
        .withBlend(BlendFunction.TRANSLUCENT).withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST).withDepthWrite(false).withCull(false).build());
    private static final RenderPipeline CAPTURE=RenderPipelinesAccessor.expertpvp$register(RenderPipeline.builder()
        .withLocation(Identifier.fromNamespaceAndPath("expertpvp","pipeline/glass_capture"))
        .withVertexShader(Identifier.fromNamespaceAndPath("expertpvp","core/glass_capture"))
        .withFragmentShader(Identifier.fromNamespaceAndPath("expertpvp","core/glass_capture"))
        .withSampler("Sampler0").withVertexFormat(DefaultVertexFormat.EMPTY,VertexFormat.Mode.TRIANGLES)
        .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST).withDepthWrite(false).withCull(false).build());
    private static final RenderPipeline MENU=RenderPipelinesAccessor.expertpvp$register(RenderPipeline.builder()
        .withLocation(Identifier.fromNamespaceAndPath("expertpvp","pipeline/glass_menu"))
        .withVertexShader(Identifier.fromNamespaceAndPath("expertpvp","core/glass_capture"))
        .withFragmentShader(Identifier.fromNamespaceAndPath("expertpvp","core/glass_menu"))
        .withVertexFormat(DefaultVertexFormat.EMPTY,VertexFormat.Mode.TRIANGLES)
        .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST).withDepthWrite(false).withCull(false).build());
    private static GpuTexture backdrop;
    private static GpuTextureView view;
    private static TextureSetup texture;
    private static int width,height;
    private static boolean requested;
    private static long lastCapture;
    private LiquidGlass(){ }
    public static void initialize(){java.util.Objects.requireNonNull(PIPELINE);}
    public static long textureBytes(){return backdrop==null?0:backdrop.getWidth(0)*(long)backdrop.getHeight(0)*4;}
    private static ClientConfig config(){
        var mc=Minecraft.getInstance();
        if(mc.screen instanceof SettingsScreen s)return s.draft();
        if(mc.screen instanceof HudEditorScreen s)return s.draft();
        return ExpertPvPClient.instance().config().get();
    }
    public static boolean submit(GuiGraphics g,int x,int y,int w,int h,float opacity,int accent,boolean shadows){
        var c=config();if(!c.liquidGlass)return false;
        var target=Minecraft.getInstance().getMainRenderTarget();
        if(target==null||target.getColorTexture()==null)return false;
        if(backdrop==null||width!=target.width||height!=target.height){
            close();width=target.width;height=target.height;
            var device=RenderSystem.getDevice();
            backdrop=device.createTexture("ExpertPvP glass backdrop",GpuTexture.USAGE_RENDER_ATTACHMENT|GpuTexture.USAGE_TEXTURE_BINDING,TextureFormat.RGBA8,(width+2)/3,(height+2)/3,1,1);
            view=device.createTextureView(backdrop);texture=TextureSetup.singleTexture(view,RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
        }
        requested=true;
        var pose=new Matrix3x2f(g.pose()).translate(x,y);
        var bounds=new ScreenRectangle(-5,-4,w+10,h+12).transformMaxBounds(pose);
        int color=ThemeManager.alpha(0xFF000000|accent,opacity);
        int phase=c.animations&&!c.reducedMotion?(int)((System.nanoTime()%12_000_000_000L)*32767/12_000_000_000L):0;
        int intensity=Math.round(c.effectIntensity*1000)+(shadows?2000:0);
        ((GuiGraphicsAccessor)g).expertpvp$renderState().submitGuiElement(new LiquidGlassState(pose,w,h,color,phase,intensity,texture,bounds,GuiScissor.capture(g)));
        return true;
    }
    public static void captureBackdrop(){
        if(!requested||backdrop==null)return;requested=false;
        long now=System.nanoTime();
        // UI values and highlights still render every frame; expensive backdrop refresh is bounded.
        if(lastCapture!=0&&now-lastCapture<1_000_000_000L/config().glassRefreshRate)return;
        lastCapture=now;
        var source=Minecraft.getInstance().getMainRenderTarget().getColorTextureView();
        if(source!=null)try(var pass=RenderSystem.getDevice().createCommandEncoder().createRenderPass(()->"ExpertPvP small glass backdrop",view,OptionalInt.empty())){
            if(Minecraft.getInstance().level==null)pass.setPipeline(MENU);
            else{pass.setPipeline(CAPTURE);pass.bindTexture("Sampler0",source,RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));}
            pass.draw(0,3);
        }
    }
    public static void close(){
        if(view!=null)view.close();if(backdrop!=null)backdrop.close();view=null;backdrop=null;texture=null;requested=false;lastCapture=0;
    }
}
