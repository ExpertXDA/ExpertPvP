package dev.expertpvp.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.expertpvp.awareness.AwarenessSettings;
import dev.expertpvp.core.ExpertPvPClient;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.client.multiplayer.PlayerInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PlayerTabOverlay.class)
public abstract class NumericTabMixin {
    @Unique private static final boolean expertpvp$otherPingRenderer =
        FabricLoader.getInstance().isModLoaded("betterpingdisplay");

    @Unique private static AwarenessSettings.Tab expertpvp$tab() {
        var app=ExpertPvPClient.instance();
        return expertpvp$otherPingRenderer||app==null?null:app.config().get().awareness.tab;
    }

    @ModifyExpressionValue(method="render",at=@At(value="CONSTANT",args="intValue=13"),require=0)
    private int expertpvp$widenLatencyColumn(int vanilla) {
        var config=expertpvp$tab();
        return config!=null&&config.enabled?Math.max(vanilla,38):vanilla;
    }

    @Inject(method="renderPingIcon",at=@At("HEAD"),cancellable=true)
    private void expertpvp$drawLatency(GuiGraphics g,int rowWidth,int x,int y,PlayerInfo info,CallbackInfo ci) {
        var config=expertpvp$tab();
        if(config==null||!config.enabled||rowWidth<38)return;
        var font=Minecraft.getInstance().font;
        int latency=((dev.expertpvp.awareness.TabLatency)info).expertpvp$hasLatency()?info.getLatency():-1;
        String label=latency<0?"—":latency+" ms";
        int textWidth=font.width(label);
        float scale=Math.min(1,35f/Math.max(1,textWidth));
        g.pose().pushMatrix();
        try {
            g.pose().translate(x+rowWidth-2-textWidth*scale,y+(9-9*scale)*.5f);
            g.pose().scale(scale,scale);
            g.drawString(font,label,0,0,config.color(latency),true);
        } finally {
            g.pose().popMatrix();
        }
        ci.cancel();
    }
}
