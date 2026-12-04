package dev.expertpvp.test.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.expertpvp.replay.p0.ReplayViewportRenderer;
import dev.expertpvp.test.ReplayP6ResourceProbe;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Observes successful owned-counter writes without changing arguments, native operations or exceptions. */
@Mixin(value=ReplayViewportRenderer.class,remap=false)
public abstract class ReplayP6ResourceAccountingMixin {
    @WrapOperation(method="*",at=@At(value="FIELD",target="Ldev/expertpvp/replay/p0/ReplayViewportRenderer;allOwnedGpuBytes:J",opcode=Opcodes.PUTSTATIC))
    private static void p6$gpu(long value,Operation<Void> original){original.call(value);ReplayP6ResourceProbe.gpu(value);}
    @WrapOperation(method="*",at=@At(value="FIELD",target="Ldev/expertpvp/replay/p0/ReplayViewportRenderer;allOwnedNativeStagingBytes:J",opcode=Opcodes.PUTSTATIC))
    private static void p6$staging(long value,Operation<Void> original){original.call(value);ReplayP6ResourceProbe.staging(value);}
}
