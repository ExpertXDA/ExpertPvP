package dev.expertpvp.mixin;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import dev.expertpvp.visual.LiquidGlass;
import net.minecraft.client.gui.render.GuiRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GuiRenderer.class)
public abstract class GuiRendererMixin {
    @Inject(method="render",at=@At("HEAD"))
    private void expertpvp$captureBackdrop(GpuBufferSlice fog,CallbackInfo ci){LiquidGlass.captureBackdrop();}
    @Inject(method="render",at=@At("TAIL"))
    private void expertpvp$retireReplayTargets(GpuBufferSlice fog,CallbackInfo ci){
        dev.expertpvp.replay.p0.ReplayViewportRenderer.endFrame();
    }
}
