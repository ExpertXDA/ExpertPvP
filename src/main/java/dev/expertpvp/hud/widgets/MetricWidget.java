package dev.expertpvp.hud.widgets;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.core.ClientState;
import dev.expertpvp.hud.HudElement;
import dev.expertpvp.visual.*;
import net.minecraft.client.resources.language.I18n;

public final class MetricWidget implements HudElement {
    private final String id;
    private double lastLeft=-1,lastRight=-1;
    private int lastValue=Integer.MIN_VALUE;
    private String value="",combined="";
    public MetricWidget(String id){this.id=id;}
    public String id(){return id;}
    public int width(ClientConfig c,ClientState s){return id.equals("cps")?94:64;}
    public int height(ClientConfig c,ClientState s){return (c.compactMetrics?29:44)+(id.equals("cps")&&c.combinedCps?13:0);}
    public void render(Context r){
        int width=width(r.config(),r.state()),height=height(r.config(),r.state());r.panel(width,height);
        if(id.equals("cps")){
            if(lastLeft!=r.state().leftCps||lastRight!=r.state().rightCps){
                lastLeft=r.state().leftCps;lastRight=r.state().rightCps;
                value=Math.round(lastLeft)+" / "+Math.round(lastRight);combined="Σ "+Math.round(lastLeft+lastRight);
            }
        }else{
            int next=id.equals("fps")?r.state().fps:r.state().ping;
            if(lastValue!=next){lastValue=next;value=id.equals("fps")?Integer.toString(next):next<0?"N/A":Integer.toString(next);}
        }
        String label=I18n.get("expertpvp.metric."+id);
        if(r.config().compactMetrics){
            float scale=Math.min(1.2f,(width-30f)/Math.max(1,r.mc().font.width(value)));
            r.type(value,8,9,scale,DesignTokens.TEXT);
            r.type(label,width-r.mc().font.width(label)*.68f-7,12,.68f,DesignTokens.SECONDARY);
        }else{
            r.type(label,8,7,.75f,DesignTokens.SECONDARY);
            float scale=Math.min(DesignTokens.METRIC,(width-16f)/Math.max(1,r.mc().font.width(value)));
            r.type(value,8,20,scale,DesignTokens.TEXT);
        }
        if(id.equals("cps")&&r.config().combinedCps)r.type(combined,8,height-11,.8f,0xFF000000|r.config().accent);
    }
}
