package dev.expertpvp.music;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.Identifier;
import dev.expertpvp.visual.GlassRenderer;

/** One GPU texture; incoming PNG is already bounded/resized on the media worker. */
public final class MusicArt {
    private static final Identifier ID=Identifier.fromNamespaceAndPath("expertpvp","music_cover");
    private static String key="";private static boolean loaded;
    private MusicArt(){}
    public static void clear(){if(loaded)Minecraft.getInstance().getTextureManager().release(ID);loaded=false;key="";}
    public static void draw(GuiGraphics g,MusicService.Track track,int x,int y,int size,int accent){
        String next=track==null?"":track.artworkKey();
        if(!next.equals(key)){clear();key=next;if(track!=null&&track.cover()!=null)try{var image=NativeImage.read(track.cover());Minecraft.getInstance().getTextureManager().register(ID,new DynamicTexture(()->"ExpertMusic cover",image));loaded=true;}catch(Exception ignored){loaded=false;}}
        if(loaded){g.blit(RenderPipelines.GUI_TEXTURED,ID,x,y,0,0,size,size,size,size);return;}
        GlassRenderer.rounded(g,x,y,size,size,Math.min(10,size/4),0x44000000|accent);
        int cx=x+size/2,cy=y+size/2;
        for(int i=0;i<5;i++){int h=(int)(size*(.15+.09*(i%3)));g.fill(cx-size/4+i*Math.max(3,size/9),cy-h/2,cx-size/4+i*Math.max(3,size/9)+Math.max(1,size/18),cy+h/2,0xCC000000|accent);}
    }
}
