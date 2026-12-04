package dev.expertpvp.mixin;

import net.minecraft.client.multiplayer.PlayerInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import dev.expertpvp.awareness.TabLatency;

@Mixin(PlayerInfo.class)
public abstract class PlayerInfoLatencyMixin implements TabLatency {
    @Unique private boolean expertpvp$latencySeen;

    @Inject(method="setLatency",at=@At("RETURN"))
    private void expertpvp$latency(int latency,CallbackInfo ci) {
        expertpvp$latencySeen=latency>=0;
    }
    @Override public boolean expertpvp$hasLatency() { return expertpvp$latencySeen; }
}
