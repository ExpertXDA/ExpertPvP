package dev.expertpvp.mixin;

import dev.expertpvp.replay.capture.platform.ClientCaptureHooks;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientLevel.class)
public abstract class ReplayCaptureClientLevelMixin {
    @Inject(method="addEntity",at=@At("RETURN"))
    private void expertpvp$added(Entity entity,CallbackInfo ci){ClientCaptureHooks.entityAdded(entity);}
    @Inject(method="removeEntity",at=@At("RETURN"))
    private void expertpvp$removed(int id,Entity.RemovalReason reason,CallbackInfo ci){ClientCaptureHooks.entityRemoved(id);}
    @Inject(method="unload",at=@At("HEAD"))
    private void expertpvp$unloaded(LevelChunk chunk,CallbackInfo ci){ClientCaptureHooks.chunkUnloaded(chunk);}
}
