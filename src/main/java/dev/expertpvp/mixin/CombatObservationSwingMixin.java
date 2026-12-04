package dev.expertpvp.mixin;

import dev.expertpvp.analytics.platform.CombatObservationHooks;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LocalPlayer.class)
public abstract class CombatObservationSwingMixin {
    @Inject(method="swing(Lnet/minecraft/world/InteractionHand;)V",at=@At("RETURN"))
    private void expertpvp$observedSwing(InteractionHand hand,CallbackInfo ci){CombatObservationHooks.swing((LocalPlayer)(Object)this,hand);}
}
