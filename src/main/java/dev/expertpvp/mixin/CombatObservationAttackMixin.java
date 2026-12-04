package dev.expertpvp.mixin;

import dev.expertpvp.analytics.platform.CombatObservationHooks;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Minecraft.class)
public abstract class CombatObservationAttackMixin {
    /** Official1.21.11: after miss/busy/feature/item guards, before all actual dispatch branches and cooldown resets. */
    @Inject(method="startAttack",at=@At(value="FIELD",target="Lnet/minecraft/core/component/DataComponents;PIERCING_WEAPON:Lnet/minecraft/core/component/DataComponentType;"))
    private void expertpvp$acceptedAttack(CallbackInfoReturnable<Boolean> cir){CombatObservationHooks.attackDispatch();}
}
