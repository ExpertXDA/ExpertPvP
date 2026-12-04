package dev.expertpvp.test.p6.candidate.mixin;
import dev.expertpvp.replay.p0.ReplayViewportRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
@Mixin(ReplayViewportRenderer.class)
public interface ReplayP6GpuAccess {
    @Accessor("allOwnedGpuBytes") static long p6$gpu(){throw new AssertionError("mixin");}
    @Accessor("allOwnedNativeStagingBytes") static long p6$nativeBytes(){throw new AssertionError("mixin");}
}
