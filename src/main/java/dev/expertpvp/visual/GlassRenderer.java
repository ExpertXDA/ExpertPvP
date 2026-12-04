package dev.expertpvp.visual;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.mixin.GuiGraphicsAccessor;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import org.joml.Matrix3x2f;
import java.util.*;
import dev.expertpvp.appearance.*;
import static dev.expertpvp.appearance.AppearanceState.Token;

/** Expert Glass 2.0 geometry is built once per size / palette, submitted as one GUI mesh. */
public final class GlassRenderer {
    public record Quad(int x0,int y0,int x1,int y1,int top,int bottom){ }
    public record Mesh(Quad[] quads,int width,int height,int outset){ }
    private record PanelKey(int w,int h,ClientConfig.Theme theme,int accent,int secondary,boolean shadow){ }
    private record ShapeKey(int w,int h,int radius){ }
    private record CustomPanelKey(int w,int h,int radius,int surface,int border,int shadow,int glow,List<AppearanceState.GradientStop> gradient){ }
    private static <K> Map<K,Mesh> cache(){return new LinkedHashMap<>(128,.75f,true){@Override protected boolean removeEldestEntry(Map.Entry<K,Mesh> entry){return size()>192;}};}
    private static final Map<PanelKey,Mesh> PANELS=cache();
    private static final Map<ShapeKey,Mesh> SHAPES=cache();
    private static final Map<CustomPanelKey,Mesh> CUSTOM=cache();
    private static final int[][] CORNERS=new int[17][];
    static{for(int r=0;r<CORNERS.length;r++){CORNERS[r]=new int[r];for(int y=0;y<r;y++)CORNERS[r][y]=Math.max(0,(int)Math.ceil(r-Math.sqrt(r*r-Math.pow(r-y-.5,2))));}}
    private GlassRenderer(){ }
    private static void rect(List<Quad> q,int x,int y,int w,int h,int top,int bottom){if(w>0&&h>0)q.add(new Quad(x,y,x+w,y+h,top,bottom));}
    private static void shape(List<Quad> q,int x,int y,int w,int h,int radius,int color){
        int r=Math.clamp(radius,0,Math.min(16,Math.min(w/2,h/2)));rect(q,x,y+r,w,h-2*r,color,color);
        for(int i=0;i<r;i++){int inset=CORNERS[r][i];rect(q,x+inset,y+i,w-2*inset,1,color,color);rect(q,x+inset,y+h-i-1,w-2*inset,1,color,color);}
    }
    /** A ring, not a translucent full rectangle stacked beneath another full rectangle. */
    private static void edge(List<Quad> q,int x,int y,int w,int h,int radius,int top,int bottom){
        int r=Math.clamp(radius,1,Math.min(16,Math.min(w/2,h/2)));
        rect(q,x+r,y,w-2*r,1,top,top);rect(q,x+r,y+h-1,w-2*r,1,bottom,bottom);
        rect(q,x,y+r,1,h-2*r,top,bottom);rect(q,x+w-1,y+r,1,h-2*r,top,bottom);
        for(int i=1;i<r;i++){
            int inset=CORNERS[r][i],previous=CORNERS[r][i-1],length=Math.max(1,previous-inset);
            rect(q,x+inset,y+i,length,1,top,top);rect(q,x+w-inset-length,y+i,length,1,top,top);
            rect(q,x+inset,y+h-i-1,length,1,bottom,bottom);rect(q,x+w-inset-length,y+h-i-1,length,1,bottom,bottom);
        }
    }
    private static void submit(GuiGraphics g,Mesh mesh,int x,int y,float opacity,int tint){
        if(opacity<=0||(tint!=0&&(tint>>>24)==0))return;
        var pose=new Matrix3x2f(g.pose()).translate(x,y);
        int o=mesh.outset();var bounds=new ScreenRectangle(-o,-o,mesh.width()+2*o,mesh.height()+2*o).transformMaxBounds(pose);
        ((GuiGraphicsAccessor)g).expertpvp$renderState().submitGuiElement(new GlassMeshState(mesh,pose,opacity,tint,bounds,GuiScissor.capture(g)));
    }
    public static void rounded(GuiGraphics g,int x,int y,int w,int h,int radius,int color){
        if(w<=0||h<=0||(color>>>24)==0)return;
        radius=ThemeManager.radius(radius);
        ShapeKey key=new ShapeKey(w,h,radius);Mesh mesh=SHAPES.get(key);
        if(mesh==null){List<Quad> quads=new ArrayList<>();shape(quads,0,0,w,h,radius,0xFFFFFFFF);mesh=new Mesh(quads.toArray(Quad[]::new),w,h,0);SHAPES.put(key,mesh);}
        submit(g,mesh,x,y,1,color);
    }
    public static void panel(GuiGraphics g,int x,int y,int w,int h,ClientConfig.Theme theme,float opacity,int accent,int secondary,boolean shadows){
        if(w<=0||h<=0)return;
        theme=ThemeManager.panelTheme(theme);
        accent=ThemeManager.color(Token.ACCENT1,0xFF000000|accent)&0xFFFFFF;
        secondary=ThemeManager.color(Token.ACCENT2,0xFF000000|secondary)&0xFFFFFF;
        if(ThemeManager.customPanel()){
            var tokens=ThemeManager.currentTokens();int radius=ThemeManager.radius(theme==ClientConfig.Theme.CLASSIC?0:theme==ClientConfig.Theme.MINIMAL?3:6);
            int surface=ThemeManager.color(Token.SURFACE,theme==ClientConfig.Theme.EXPERT_GLASS?DesignTokens.SURFACE:theme==ClientConfig.Theme.MINIMAL?0xB0090D16:0xC010131B);
            int border=ThemeManager.color(Token.BORDER,theme==ClientConfig.Theme.CLASSIC?0x70747F95:0x708CA1BD);
            int shadow=ThemeManager.color(Token.SHADOW,shadows?0x26000000:0),glow=ThemeManager.color(Token.GLOW,0);
            var gradient=tokens.gradient();
            var customKey=new CustomPanelKey(w,h,radius,surface,border,shadow,glow,gradient);Mesh mesh=CUSTOM.get(customKey);
            if(mesh==null){List<Quad> quads=new ArrayList<>();if((shadow>>>24)!=0)edge(quads,-2,1,w+4,h+3,Math.max(1,radius+2),ThemeManager.alpha(shadow,.3f),shadow);if((glow>>>24)!=0)edge(quads,-1,-1,w+2,h+2,Math.max(1,radius+1),glow,glow);shape(quads,0,0,w,h,radius,surface);if((border>>>24)!=0)edge(quads,0,0,w,h,Math.max(1,radius),border,border);int inset=Math.max(2,radius);for(int i=0;i<16;i++){int a=inset+(w-2*inset)*i/16,b=inset+(w-2*inset)*(i+1)/16;int color=ThemeEngine.sampleGradient(gradient,i/15d).argb();rect(quads,a,0,b-a,1,color,color);}mesh=new Mesh(quads.toArray(Quad[]::new),w,h,4);CUSTOM.put(customKey,mesh);}submit(g,mesh,x,y,opacity,0);return;
        }
        if(theme==ClientConfig.Theme.EXPERT_GLASS&&LiquidGlass.submit(g,x,y,w,h,opacity,accent,shadows))return;
        PanelKey key=new PanelKey(w,h,theme,accent,secondary,shadows);Mesh mesh=PANELS.get(key);
        if(mesh==null){
            List<Quad> quads=new ArrayList<>();
            if(theme==ClientConfig.Theme.MINIMAL){
                shape(quads,0,0,w,h,3,0xB0090D16);rect(quads,0,5,1,h-10,0xFF000000|accent,0xFF000000|accent);
            }else if(theme==ClientConfig.Theme.CLASSIC){
                rect(quads,0,0,w,h,0xC010131B,0xC010131B);rect(quads,0,0,w,1,0x70747F95,0x70747F95);
                rect(quads,0,h-1,w,1,0x40444B5B,0x40444B5B);
            }else{
                if(shadows){
                    edge(quads,-3,1,w+6,h+5,9,0x08000000,0x10000000);
                    edge(quads,-2,1,w+4,h+3,8,0x10000000,0x1A000000);
                    edge(quads,-1,1,w+2,h+1,7,0x16000000,0x26000000);
                }
                shape(quads,0,0,w,h,6,DesignTokens.SURFACE);
                // Two low-opacity optical layers. Combined transmission stays above 40%.
                rect(quads,5,1,w-10,h-2,0x16C2D8F0,0x28040710);
                shape(quads,1,1,w-2,h-2,5,0x16080C18);
                edge(quads,0,0,w,h,6,0x94BAD6EB,0x364B536F);
                edge(quads,1,1,w-2,h-2,5,0x16FFFFFF,0x12000000);
                // Clipped, diagonal reflected light, cached with the static mesh.
                for(int row=2;row<h-2;row++){
                    int inset=row<6?CORNERS[6][row]:row>=h-6?CORNERS[6][h-row-1]:1;
                    int a=Math.max(inset+1,(int)(w*.62-row*.72)),b=Math.min(w-inset-1,a+Math.max(6,w/5));
                    int reflection=ThemeManager.alpha(0x18E8F5FF,1-row/(float)Math.max(1,h));
                    rect(quads,a,row,b-a,1,reflection,reflection);
                }
                for(int i=0;i<8;i++){
                    int color=ThemeManager.alpha(ThemeManager.mix(0xFF000000|accent,0xFF000000|secondary,i/7f),.38f);
                    int a=6+(w-12)*i/8,b=6+(w-12)*(i+1)/8;rect(quads,a,0,b-a,1,color,color);
                }
                rect(quads,7,1,Math.min(w-14,Math.max(11,w/3)),1,0x70F0F8FF,0x70F0F8FF);
            }
            mesh=new Mesh(quads.toArray(Quad[]::new),w,h,shadows?6:0);PANELS.put(key,mesh);
        }
        submit(g,mesh,x,y,opacity,0);
    }
}
