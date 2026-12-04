package dev.expertpvp.test.p6.shared.mixin;

import dev.expertpvp.test.p6.shared.ReplayP6Samples;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Identical instrumentation bytecode on the old and current client. */
@Mixin(Minecraft.class)
public abstract class ReplayP6FrameMixin {
    @Unique private long expertpvp$p6FrameStart;
    @Inject(method="runTick",at=@At("HEAD"))
    private void p6$begin(boolean render,CallbackInfo ci){if(render)expertpvp$p6FrameStart=System.nanoTime();}
    @Inject(method="runTick",at=@At("RETURN"))
    private void p6$frame(boolean render,CallbackInfo ci){if(render){long now=System.nanoTime();ReplayP6Samples.frame(now,now-expertpvp$p6FrameStart);}}
    @Inject(method="tick",at=@At("HEAD"))
    private void p6$tick(CallbackInfo ci){ReplayP6Samples.clientTick();}
}
