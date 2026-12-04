package dev.expertpvp.hud;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.core.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.world.scores.DisplaySlot;
import java.util.*;

/** Cached bounded rectangle packing. Runs only when layout, screen or measured widget size changes. */
public final class SafeLayout {
    public record Zone(float x,float y,float width,float height) {
        public boolean intersects(HudLayout.Bounds b,float gap){return b.x()<x+width+gap&&b.x()+b.width()+gap>x&&b.y()<y+height+gap&&b.y()+b.height()+gap>y;}
    }
    private static final String[] ORDER={"fps","ping","keystrokes","effects","armor","health","cps","crosshair","attack","music"};
    private final Map<String,HudLayout.Bounds> resolved=new HashMap<>();
    private final List<Zone> zones=new ArrayList<>(),occupied=new ArrayList<>();
    private int hash=Integer.MIN_VALUE;
    public List<Zone> zones(){return zones;}
    public HudLayout.Bounds resolved(String id){return resolved.get(id);}

    public HudLayout.Bounds get(String id,ModuleRegistry registry,ClientConfig c,ClientState state,int sw,int sh){
        prepare(registry,c,state,sw,sh);return resolved.get(id);
    }
    public void prepare(ModuleRegistry registry,ClientConfig c,ClientState state,int sw,int sh){
        var mc=Minecraft.getInstance();
        boolean chat=mc.screen instanceof ChatScreen;
        boolean scoreboard=mc.level!=null&&mc.level.getScoreboard().getDisplayObjective(DisplaySlot.SIDEBAR)!=null;
        int signature=31*sw+sh;
        signature=31*signature+(c.safeZones?1:0);signature=31*signature+(c.avoidOverlap?1:0);
        signature=31*signature+(chat?1:0);signature=31*signature+(scoreboard?1:0);signature=31*signature+(c.hideVanillaEffects?1:0);
        signature=31*signature+state.chatWidth;signature=31*signature+state.chatHeight;
        for(String id:ORDER){
            var w=c.widgets.get(id);var e=registry.get(id);
            signature=31*signature+Double.hashCode(w.x);signature=31*signature+Double.hashCode(w.y);
            signature=31*signature+w.anchor.ordinal();signature=31*signature+Float.floatToIntBits(w.scale);
            signature=31*signature+(w.enabled?1:0);signature=31*signature+w.visibility.ordinal();
            signature=31*signature+e.width(c,state);signature=31*signature+e.height(c,state);
        }
        if(signature==hash)return;hash=signature;resolved.clear();zones.clear();occupied.clear();
        if(c.safeZones){
            zones.add(new Zone(sw/2f-105,sh-56,210,56)); // hotbar, food, air and experience remain vanilla
            zones.add(new Zone(sw-92,sh-108,92,108)); // first-person held item corner
            if(!c.hideVanillaEffects||!c.widgets.get("effects").enabled)zones.add(new Zone(sw-130,0,130,30));
            if(chat)zones.add(new Zone(0,Math.max(0,sh-state.chatHeight-44),Math.min(sw-8,state.chatWidth),state.chatHeight+44));
            else if(state.chatHeight>0)zones.add(new Zone(0,Math.max(0,sh-state.chatHeight-44),Math.min(sw-8,state.chatWidth),state.chatHeight+8));
            if(scoreboard)zones.add(new Zone(sw-150,sh*.24f,150,sh*.49f));
        }
        // A small GUI gets the same composition at a fitted scale, instead of overlapping the hotbar.
        for(int step=0;step<=16;step++){
            float fitted=1-step*.05f;
            occupied.clear();occupied.addAll(zones);resolved.clear();boolean complete=true;
            for(String id:new String[]{"crosshair","attack"}){
                var w=c.widgets.get(id);var e=registry.get(id);
                var b=HudLayout.resolve(w,sw,sh,e.width(c,state),e.height(c,state),w.scale);
                resolved.put(id,b);if(w.enabled)occupied.add(new Zone(b.x(),b.y(),b.width(),b.height()));
            }
            for(String id:ORDER){
                if(resolved.containsKey(id))continue;
                var w=c.widgets.get(id);var e=registry.get(id);
                var original=HudLayout.resolve(w,sw,sh,e.width(c,state),e.height(c,state),w.scale*fitted);
                var b=w.enabled&&(c.safeZones||c.avoidOverlap)?fit(original,sw,sh,occupied):original;
                if(b==null){complete=false;b=original;}
                resolved.put(id,b);
                if(w.enabled&&c.avoidOverlap)occupied.add(new Zone(b.x(),b.y(),b.width(),b.height()));
            }
            if(complete||(!c.safeZones&&!c.avoidOverlap))break;
        }
    }
    private static HudLayout.Bounds fit(HudLayout.Bounds original,int sw,int sh,List<Zone> obstacles){
        if(clear(original,obstacles))return original;
        float[] xs=new float[obstacles.size()*2+6],ys=new float[xs.length];
        xs[0]=original.x();ys[0]=original.y();xs[1]=ys[1]=6;
        xs[2]=sw-original.width()-6;ys[2]=sh-original.height()-6;
        xs[3]=(sw-original.width())/2;ys[3]=(sh-original.height())/2;
        xs[4]=ys[4]=0;xs[5]=sw-original.width();ys[5]=sh-original.height();
        int index=6;
        for(var z:obstacles){xs[index]=z.x-original.width()-8;ys[index++]=z.y-original.height()-8;xs[index]=z.x+z.width+8;ys[index++]=z.y+z.height+8;}
        HudLayout.Bounds best=null;double cost=Double.POSITIVE_INFINITY;
        for(float x:xs)for(float y:ys){
            if(x<0||y<0||x+original.width()>sw||y+original.height()>sh)continue;
            double next=(x-original.x())*(x-original.x())+(y-original.y())*(y-original.y());
            if(next>=cost)continue;
            var candidate=new HudLayout.Bounds(x,y,original.width(),original.height(),original.scale());
            if(clear(candidate,obstacles)){best=candidate;cost=next;}
        }
        return best;
    }
    private static boolean clear(HudLayout.Bounds b,List<Zone> obstacles){for(var z:obstacles)if(z.intersects(b,3))return false;return true;}
}
