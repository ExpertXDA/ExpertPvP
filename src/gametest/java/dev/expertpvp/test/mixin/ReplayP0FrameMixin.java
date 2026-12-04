package dev.expertpvp.test.mixin;

import dev.expertpvp.test.ReplayP0Probe;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class ReplayP0FrameMixin {
    @Inject(method = "runTick", at = @At("HEAD"))
    private void expertpvp$identityBeforeFrame(boolean render, CallbackInfo ci) {
        ReplayP0Probe.frame((Minecraft) (Object) this);
    }

    @Inject(method = "runTick", at = @At("RETURN"))
    private void expertpvp$identityAfterFrame(boolean render, CallbackInfo ci) {
        ReplayP0Probe.frame((Minecraft) (Object) this);
    }
}
