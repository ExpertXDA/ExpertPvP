package dev.expertpvp.mixin;

import dev.expertpvp.replay.capture.platform.ClientCaptureHooks;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelChunkSection.class)
public abstract class ReplayCaptureSectionMixin {
    @Inject(method="read",at=@At("HEAD"))
    private void expertpvp$sectionBulkBefore(CallbackInfo ci){ClientCaptureHooks.bulkReadHead(this);}
    @Inject(method="read",at=@At("RETURN"))
    private void expertpvp$sectionBulkAfter(CallbackInfo ci){ClientCaptureHooks.bulkReadReturn(this);}
    @Inject(method="readBiomes",at=@At("RETURN"))
    private void expertpvp$sectionBiomes(CallbackInfo ci){ClientCaptureHooks.sectionAuxChanged((LevelChunkSection)(Object)this);}
}
