package dev.expertpvp.mixin;

import dev.expertpvp.analytics.platform.CombatObservationHooks;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MouseHandler.class)
public abstract class CombatObservationMouseMixin {
    @Inject(method="onButton",at=@At("HEAD"))
    private void expertpvp$physicalPress(long window,MouseButtonInfo button,int action,CallbackInfo ci){CombatObservationHooks.mouse(window,button,action);}
}
