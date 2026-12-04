package dev.expertpvp.mixin;

import dev.expertpvp.replay.capture.platform.ClientCaptureHooks;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.util.BitStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

/** Observes the actual storage commit, including public direct palette setters. Never changes return values. */
@Mixin(PalettedContainer.class)
public abstract class ReplayCapturePaletteMixin {
    @Redirect(method="getAndSet(ILjava/lang/Object;)Ljava/lang/Object;",at=@At(value="INVOKE",target="Lnet/minecraft/util/BitStorage;getAndSet(II)I"))
    private int expertpvp$paletteCommit(BitStorage storage,int index,int value,int originalIndex,Object after){
        return ClientCaptureHooks.storageGetAndSet((PalettedContainer<?>)(Object)this,storage,index,value,after);
    }
    @Redirect(method="set(ILjava/lang/Object;)V",at=@At(value="INVOKE",target="Lnet/minecraft/util/BitStorage;set(II)V"))
    private void expertpvp$paletteSet(BitStorage storage,int index,int value,int originalIndex,Object after){
        ClientCaptureHooks.storageSet((PalettedContainer<?>)(Object)this,storage,index,value,after);
    }
    @Inject(method="read",at=@At("HEAD"))
    private void expertpvp$paletteBulkBefore(CallbackInfo ci){ClientCaptureHooks.bulkReadHead(this);}
    @Inject(method="read",at=@At("RETURN"))
    private void expertpvp$paletteBulkAfter(CallbackInfo ci){ClientCaptureHooks.bulkReadReturn(this);}
}
