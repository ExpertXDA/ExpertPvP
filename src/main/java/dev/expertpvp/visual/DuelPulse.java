package dev.expertpvp.visual;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.duel.ServerDuelProfile;
import dev.expertpvp.mixin.GuiGraphicsAccessor;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.render.state.GuiElementRenderState;
import net.minecraft.client.renderer.RenderPipelines;
import org.joml.Matrix3x2f;
import java.util.Random;

/** One brief cosmetic overlay. No camera transforms, framebuffer capture or active idle pass. */
public final class DuelPulse {
    private record Ray(int side,float along,float reach,float width,float delay){ }
    private Ray[] rays=new Ray[0];
    private long began;
    private int duration,color;
    private float intensity;
    public void start(ServerDuelProfile.Notification settings){
        if(!settings.visual)return;
        duration=settings.durationMillis;color=settings.color;intensity=settings.intensity;began=System.nanoTime();
        Random random=new Random();rays=new Ray[30];
        for(int i=0;i<rays.length;i++)rays[i]=new Ray(i%4,.03f+random.nextFloat()*.94f,.30f+random.nextFloat()*.24f,
                .005f+random.nextFloat()*.013f,random.nextFloat()*.10f);
    }
    public void clear(){began=0;rays=new Ray[0];}
    public boolean active(){return began!=0;}
    public void render(GuiGraphics g,ClientConfig config){
        if(began==0)return;
        try(var appearance=ThemeManager.scope(config,"notification",null)){
        float phase=(System.nanoTime()-began)/(duration*1_000_000f);
        if(phase>=1){clear();return;}
        if(g.guiWidth()<=0||g.guiHeight()<=0)return;
        if(!ThemeManager.decorationsAllowed())return;
        g.nextStratum();
        int themed=ThemeManager.color(dev.expertpvp.appearance.AppearanceState.Token.ACCENT1,0xFF000000|color);
        int band=ThemeManager.color(dev.expertpvp.appearance.AppearanceState.Token.SURFACE,0xFF041224);
        float strength=(themed>>>24)==255?intensity:intensity*((themed>>>24)/255f);
        ((GuiGraphicsAccessor)g).expertpvp$renderState().submitGuiElement(new State(new Matrix3x2f(g.pose()),
                g.guiWidth(),g.guiHeight(),phase,strength,themed,band,rays,!ThemeManager.animate(config)));
        }
    }
    private record State(Matrix3x2f pose,int width,int height,float phase,float intensity,int color,int bandTint,Ray[] rays,boolean reduced)
            implements GuiElementRenderState {
        @Override public RenderPipeline pipeline(){return RenderPipelines.GUI;}
        @Override public TextureSetup textureSetup(){return TextureSetup.noTexture();}
        @Override public ScreenRectangle scissorArea(){return null;}
        @Override public ScreenRectangle bounds(){return new ScreenRectangle(0,0,width,height).transformMaxBounds(pose);}
        private static int ink(int rgb,float alpha){return (Math.clamp(Math.round(alpha*255),0,255)<<24)|(rgb&0xFFFFFF);}
        private void vertex(VertexConsumer v,float x,float y,int c){v.addVertexWith2DPose(pose,x,y).setColor(c);}
        private void quad(VertexConsumer v,float ax,float ay,float bx,float by,float cx,float cy,float dx,float dy,int a,int b,int c,int d){
            // Vanilla GUI culls the opposite winding, including rotated ray quads.
            if((bx-ax)*(cy-ay)-(by-ay)*(cx-ax)>0){
                vertex(v,ax,ay,a);vertex(v,dx,dy,d);vertex(v,cx,cy,c);vertex(v,bx,by,b);
            }else{vertex(v,ax,ay,a);vertex(v,bx,by,b);vertex(v,cx,cy,c);vertex(v,dx,dy,d);}
        }
        @Override public void buildVertices(VertexConsumer v){
            float envelope=(float)Math.pow(Math.max(0,Math.sin(phase*Math.PI)),.85)*intensity;
            float band=Math.min(width,height)*.16f;
            for(int i=0;i<18;i++){
                float a=i/18f,b=(i+1)/18f,x0=band*a,x1=band*b;
                float nearOpacity=(1-a)*(1-a)*envelope*(reduced?.17f:.38f),farOpacity=(1-b)*(1-b)*envelope*(reduced?.17f:.38f);
                if((bandTint>>>24)!=255){nearOpacity*=(bandTint>>>24)/255f;farOpacity*=(bandTint>>>24)/255f;}
                int near=ink(bandTint,nearOpacity),far=ink(bandTint,farOpacity);
                quad(v,0,x0,0,x1,width,x1,width,x0,near,far,far,near);
                quad(v,0,height-x0,0,height-x1,width,height-x1,width,height-x0,near,far,far,near);
                quad(v,x0,0,x1,0,x1,height,x0,height,near,far,far,near);
                quad(v,width-x0,0,width-x1,0,width-x1,height,width-x0,height,near,far,far,near);
            }
            for(Ray ray:rays){
                float t=reduced?.35f:Math.clamp((phase-ray.delay)/(1-ray.delay),0,1);
                float ox=switch(ray.side){case 0,2->width*ray.along;case 1->width+2;default->-2;};
                float oy=switch(ray.side){case 1,3->height*ray.along;case 0->-2;default->height+2;};
                float vx=width/2f-ox,vy=height/2f-oy,len=(float)Math.hypot(vx,vy),px=-vy/len,py=vx/len;
                float reach=ray.reach*(.18f+.82f*AnimationEngine.easeOut(t));
                float tx=ox+vx*reach,ty=oy+vy*reach,w=ray.width*Math.min(width,height);
                for(int layer=0;layer<3;layer++){
                    float factor=layer==0?2.6f:layer==1?1.4f:.65f;
                    int rgb=layer==2?ThemeManager.mix(0xFF000000|color,0xFFFFFFFF,.52f):color;
                    int bright=ink(rgb,envelope*(reduced?.07f:layer==0?.085f:layer==1?.24f:.60f)),transparent=ink(rgb,0);
                    for(int side:new int[]{-1,1})
                        quad(v,ox,oy,tx,ty,tx+px*w*.10f*side,ty+py*w*.10f*side,ox+px*w*factor*side,oy+py*w*factor*side,bright,transparent,transparent,transparent);
                }
            }
        }
    }
}
