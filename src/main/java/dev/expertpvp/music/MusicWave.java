package dev.expertpvp.music;

import dev.expertpvp.visual.ThemeManager;
import net.minecraft.client.gui.GuiGraphics;

/** Decorative transport animation, no audio capture or claim of FFT analysis. */
public final class MusicWave {
    private MusicWave(){}
    public static void draw(GuiGraphics g,int x,int y,int width,int amplitude,double phase,float activity,float opacity,int accent){
        int count=Math.max(1,width/4);
        for(int i=0;i<count;i++){
            double wave=(Math.sin(phase*3.4+i*.63)+Math.sin(phase*5.1-i*.37)+2)/4;
            double envelope=.3+.7*Math.sin(Math.PI*(i+.5)/count);
            int h=Math.round((float)(activity*amplitude*(.2+.8*wave)*envelope));
            int color=ThemeManager.alpha(0xFF000000|accent,opacity*(.18f+activity*.28f));
            int px=x+i*4;g.fill(px,y-h,Math.min(x+width,px+2),y+h+1,color);
        }
    }
}
