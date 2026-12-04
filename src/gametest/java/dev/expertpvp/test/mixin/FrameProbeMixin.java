package dev.expertpvp.test.mixin;

import dev.expertpvp.test.PerformanceProbeClient;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class FrameProbeMixin {
    @Unique private long expertpvp$probeStart;
    @Inject(method="runTick",at=@At("HEAD"))
    private void expertpvp$beginFrame(boolean render,CallbackInfo ci){expertpvp$probeStart=System.nanoTime();}
    @Inject(method="runTick",at=@At("RETURN"))
    private void expertpvp$endFrame(boolean render,CallbackInfo ci){if(render)PerformanceProbeClient.frame(System.nanoTime()-expertpvp$probeStart);}
}
