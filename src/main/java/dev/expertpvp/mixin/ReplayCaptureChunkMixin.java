package dev.expertpvp.mixin;

import dev.expertpvp.replay.capture.platform.ClientCaptureHooks;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelChunk.class)
public abstract class ReplayCaptureChunkMixin {
    @Inject(method="replaceWithPacketData",at=@At("HEAD"))
    private void expertpvp$chunkBefore(CallbackInfo ci){ClientCaptureHooks.chunkBulkHead((LevelChunk)(Object)this);}
    @Inject(method="replaceWithPacketData",at=@At("RETURN"))
    private void expertpvp$chunkAfter(CallbackInfo ci){ClientCaptureHooks.chunkBulkReturn((LevelChunk)(Object)this);}
    @Inject(method="replaceBiomes",at=@At("RETURN"))
    private void expertpvp$biomesAfter(CallbackInfo ci){ClientCaptureHooks.chunkAuxChanged((LevelChunk)(Object)this);}
}
