package dev.expertpvp.hud.widgets;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.appearance.AppearanceState.Token;
import dev.expertpvp.visual.ThemeManager;
import dev.expertpvp.core.ClientState;
import dev.expertpvp.hud.HudElement;
import dev.expertpvp.visual.*;
import net.minecraft.client.resources.language.I18n;

public final class KeystrokesWidget implements HudElement {
    private final AnimationEngine.Channel[] presses=new AnimationEngine.Channel[9];
    private static final String[] STANDARD={"W","A","S","D","SPACE","SHIFT","CTRL","LMB","RMB"};
    public KeystrokesWidget(){for(int i=0;i<presses.length;i++)presses[i]=new AnimationEngine.Channel();}
    public String id(){return "keystrokes";}
    public int width(ClientConfig c,ClientState s){return 3*c.keySize+2*c.keyGap+12;}
    public int height(ClientConfig c,ClientState s){int rows=c.compactKeys?4:5;return rows*c.keySize+(rows-1)*c.keyGap+12;}
    public void render(Context r){
        int s=r.config().keySize,g=r.config().keyGap,step=s+g,w=width(r.config(),r.state());
        r.panel(w,height(r.config(),r.state()));
        BrandMark.draw(r.g(),7,8,14,r.opacity()*.85f);
        key(r,0,6+step,6,s,s);
        key(r,1,6,6+step,s,s);key(r,2,6+step,6+step,s,s);key(r,3,6+2*step,6+step,s,s);
        if(r.config().compactKeys){
            key(r,4,6,6+step*2,s*2+g,s);key(r,6,6+2*step,6+step*2,s,s);
            key(r,5,6,6+step*3,s,s);key(r,7,6+step,6+step*3,s,s);key(r,8,6+step*2,6+step*3,s,s);
        }else{
            key(r,4,6,6+step*2,w-12,s);
            int half=(w-12-g)/2;
            key(r,5,6,6+step*3,half,s);key(r,6,6+half+g,6+step*3,half,s);
            key(r,7,6,6+step*4,half,s);key(r,8,6+half+g,6+step*4,half,s);
        }
    }
    private void key(Context r,int i,int x,int y,int w,int h){
        boolean down=r.keys().down[i];
        if(r.preview()&&r.animate())down|=i==(r.now()/430_000_000L)%9;
        float t=presses[i].update(down?1:0,r.now(),down?DesignTokens.PRESS:DesignTokens.RELEASE,r.animate());
        int accent=ThemeManager.color(i>=7?Token.ACCENT2:Token.ACCENT1,0xFF000000|(i>=7?r.config().secondaryAccent:r.config().accent))&0xFFFFFF;
        float intensity=r.config().effectIntensity;
        float shrink=1-t*.075f*intensity;
        r.g().pose().pushMatrix();r.g().pose().translate(x+w/2f,y+h/2f);r.g().pose().scale(shrink,shrink);r.g().pose().translate(-w/2f,-h/2f);
        if(ThemeManager.decorationsAllowed()&&r.config().keyGlow&&t>.01f&&intensity>0){
            GlassRenderer.rounded(r.g(),-2,-2,w+4,h+4,5,r.color(ThemeManager.alpha(0xFF000000|accent,t*.13f*intensity)));
            GlassRenderer.rounded(r.g(),-1,-1,w+2,h+2,4,r.color(ThemeManager.alpha(0xFF000000|accent,t*.3f*intensity)));
        }
        GlassRenderer.rounded(r.g(),0,0,w,h,4,r.color(ThemeManager.mix(0x304A5B72,0x70000000|accent,t*.65f)));
        GlassRenderer.rounded(r.g(),1,1,w-2,h-2,3,r.color(ThemeManager.mix(0x24101927,0x50000000|accent,t*.32f)));
        r.g().fill(4,h-2,w-4,h-1,r.color(ThemeManager.alpha(0xFF000000|accent,.08f+t*.72f)));
        String label=r.config().standardKeyLabels?STANDARD[i]:r.keys().labels[i];
        if(label==null)label=STANDARD[i];
        if(i==7&&r.config().standardKeyLabels)label=I18n.get("expertpvp.lmb");
        if(i==8&&r.config().standardKeyLabels)label=I18n.get("expertpvp.rmb");
        float typeScale=Math.min(.92f,(w-5f)/Math.max(1,r.mc().font.width(label)));
        r.type(label,(w-r.mc().font.width(label)*typeScale)/2,(h-8*typeScale)/2,typeScale,ThemeManager.mix(ThemeManager.textColor(DesignTokens.SECONDARY),ThemeManager.textColor(DesignTokens.TEXT),t));
        r.g().pose().popMatrix();
    }
}
