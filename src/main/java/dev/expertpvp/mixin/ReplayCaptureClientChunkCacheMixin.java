package dev.expertpvp.mixin;

import dev.expertpvp.replay.capture.platform.ClientCaptureHooks;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(ClientChunkCache.class)
public abstract class ReplayCaptureClientChunkCacheMixin {
    @Inject(method="replaceWithPacketData",at=@At("RETURN"))
    private void expertpvp$chunkInstalled(CallbackInfoReturnable<LevelChunk> result){ClientCaptureHooks.chunkAvailable(result.getReturnValue());}
    @Inject(method="updateViewRadius",at=@At("RETURN"))
    private void expertpvp$viewChanged(CallbackInfo ci){ClientCaptureHooks.viewChanged();}
    @Inject(method="onLightUpdate",at=@At("RETURN"))
    private void expertpvp$lightChanged(LightLayer layer,SectionPos section,CallbackInfo ci){ClientCaptureHooks.lightChanged(section,layer);}
}
