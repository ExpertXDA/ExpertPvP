package dev.expertpvp.hud.widgets;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.appearance.AppearanceState.Token;
import dev.expertpvp.visual.ThemeManager;
import dev.expertpvp.core.ClientState;
import dev.expertpvp.hud.HudElement;
import dev.expertpvp.visual.*;
import net.minecraft.world.item.*;
import net.minecraft.client.resources.language.I18n;

public final class ArmorWidget implements HudElement {
    private ItemStack[] samples;
    private final int[] lastMax={-1,-1,-1,-1},lastRemaining={-1,-1,-1,-1};
    private final String[] labels=new String[4];
    private final ClientConfig.Durability[] formats=new ClientConfig.Durability[4];
    private final AnimationEngine.Channel[] bars=new AnimationEngine.Channel[4],presence=new AnimationEngine.Channel[4];
    private final ItemStack[] previous={ItemStack.EMPTY,ItemStack.EMPTY,ItemStack.EMPTY,ItemStack.EMPTY};
    public ArmorWidget(){for(int i=0;i<4;i++){bars[i]=new AnimationEngine.Channel();presence[i]=new AnimationEngine.Channel();}}
    public String id(){return "armor";}
    public int width(ClientConfig c,ClientState s){return 122;}
    public int height(ClientConfig c,ClientState s){return 100;}
    public void render(Context r){
        if(samples==null)samples=new ItemStack[]{new ItemStack(Items.DIAMOND_HELMET),new ItemStack(Items.DIAMOND_CHESTPLATE),new ItemStack(Items.DIAMOND_LEGGINGS),new ItemStack(Items.DIAMOND_BOOTS)};
        r.panel(122,100);
        r.type(I18n.get("expertpvp.widget.armor"),8,7,.74f,DesignTokens.SECONDARY);
        for(int i=0;i<4;i++){
            ItemStack item=r.preview()&&!r.state().present?samples[i]:r.state().armor[i];
            float visible=presence[i].update(item.isEmpty()?0:1,r.now(),DesignTokens.PANEL,r.animate());
            if(!item.isEmpty())previous[i]=item;
            int y=20+i*19;
            int max=item.isDamageableItem()?item.getMaxDamage():0;
            int remaining=Math.clamp(max-item.getDamageValue(),0,Math.max(0,max));
            float fill=bars[i].update(max<=0?1:remaining/(float)max,r.now(),DesignTokens.BAR,r.animate());
            int cool=ThemeManager.color(Token.ARMOR,0xff000000|r.config().accent);
            int tint=max<=0?cool:durabilityColor(cool,fill,r.config().awareness.durability.threshold/100f);
            if(!item.isEmpty()){
                GlassRenderer.rounded(r.g(),5,y-1,111,19,4,r.color(ThemeManager.alpha(tint,.21f)));
                r.g().fill(28,y+1,29,y+15,r.color(ThemeManager.alpha(tint,.8f)));
            }
            GlassRenderer.rounded(r.g(),7,y,18,17,3,r.color(0xFF1C2231));
            r.g().fill(99+i*4,9,101+i*4,11,r.color(item.isEmpty()?0xFF40485B:tint));
            if(!previous[i].isEmpty()&&visible>.01){
                float scale=.78f+.22f*visible;
                r.g().pose().pushMatrix();r.g().pose().translate(16, y+8.5f);r.g().pose().scale(scale,scale);r.g().pose().translate(-8,-8);
                r.g().renderItem(previous[i],0,0);r.g().pose().popMatrix();
            }
            if(item.isEmpty()){
                if(visible<.01)previous[i]=ItemStack.EMPTY;
                r.type("—",32,y+3,.85f,DesignTokens.QUIET);
                r.g().fill(32,y+13,106,y+15,r.color(0xFF232A39));continue;
            }
            if(lastMax[i]!=max||lastRemaining[i]!=remaining||formats[i]!=r.config().durability){
                labels[i]=max<=0?"∞":switch(r.config().durability){case REMAINING->Integer.toString(remaining);case REMAINING_MAX->remaining+" / "+max;case PERCENT->Math.round(remaining*100d/max)+"%";};
                lastMax[i]=max;lastRemaining[i]=remaining;formats[i]=r.config().durability;
            }
            float textScale=Math.min(.98f,80f/Math.max(1,r.mc().font.width(labels[i])));
            r.type(labels[i],32,y+1,textScale,ThemeManager.mix(tint,DesignTokens.TEXT,.33f));
            r.g().fill(32,y+12,112,y+15,r.color(0xff232a39));
            int length=Math.round(80*fill);
            if(length>0)r.g().fill(32,y+12,32+length,y+15,r.color(tint));
        }
    }
    private static int durabilityColor(int cool,float fill,float critical){
        if(fill>=.999f)return cool;
        float pinkAt=critical+(.96f-critical)*.44f;
        if(critical>=.96f||fill<=critical)return 0xffff4d62;
        if(fill>=pinkAt)
            return ThemeManager.mix(0xffff81c6,cool,Math.clamp((fill-pinkAt)/(.96f-pinkAt),0,1));
        return ThemeManager.mix(0xffff4d62,0xffff81c6,(fill-critical)/(pinkAt-critical));
    }
}
