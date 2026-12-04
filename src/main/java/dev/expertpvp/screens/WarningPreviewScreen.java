package dev.expertpvp.screens;

import dev.expertpvp.awareness.CombatWarnings;
import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.visual.GlassRenderer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;

final class WarningPreviewScreen extends Screen {
    private final Screen parent;
    private final ClientConfig draft;
    private final boolean tab;
    private final CombatWarnings preview=new CombatWarnings();
    private int mask;

    WarningPreviewScreen(Screen parent,ClientConfig draft,int mask,boolean tab) {
        super(Component.translatable(tab?"expertpvp.section.tab":"expertpvp.awareness.preview"));
        this.parent=parent;
        this.draft=draft;
        this.tab=tab;
        this.mask=mask;
    }

    @Override protected void init() {
        int y=height/2+18;
        if(!tab) {
            var kinds=dev.expertpvp.awareness.AwarenessSettings.Warning.values();
            int w=Math.min(105,(width-18)/3);
            int left=(width-3*w)/2;
            for(var kind:kinds) {
                int bit=1<<kind.ordinal();
                var text=Component.translatable("expertpvp.awareness."+kind.name().toLowerCase(java.util.Locale.ROOT));
                addRenderableWidget(new GlassToggle(left+kind.ordinal()*w,y,w-3,text.getString(),()->(mask&bit)!=0,enabled->{
                    if(enabled)mask|=bit;else mask&=~bit;
                },()->draft));
            }
        }
        addRenderableWidget(new GlassButton(width/2-46,y+34,92,22,Component.translatable("gui.back"),this::onClose,()->draft));
    }

    @Override public void render(GuiGraphics g,int x,int y,float partial) {
        g.fillGradient(0,0,width,height,0xff142035,0xff080c18);
        g.drawCenteredString(font,title,width/2,height/2-47,0xffeaf4ff);
        if(tab) {
            var palette=draft.awareness.tab;
            int w=Math.min(260,width-30), left=(width-w)/2, top=height/2-21;
            GlassRenderer.panel(g,left,top,w,34,draft.theme,1,draft.accent,draft.secondaryAccent,false);
            for(int i=0;i<4;i++) {
                int center=left+(i*2+1)*w/8, value=palette.stops[i], ink=palette.color(value);
                g.drawCenteredString(font,I18n.get("expertpvp.awareness.milliseconds",value),center,top+10,ink);
                g.fill(center-w/12,top+23,center+w/12,top+25,ink);
            }
        } else {
            int cx=width/2, cy=height/2-12;
            g.fill(cx-6,cy,cx+7,cy+1,0xffd9e5f5);
            g.fill(cx,cy-6,cx+1,cy+7,0xffd9e5f5);
            preview.render(g,draft,false,mask);
        }
        super.render(g,x,y,partial);
    }

    @Override public void onClose(){minecraft.setScreen(parent);}
    @Override public boolean isPauseScreen(){return false;}
}
