package dev.expertpvp.mixin;

import dev.expertpvp.replay.render.resources.ReplayReloadObserver;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.concurrent.CompletableFuture;

@Mixin(Minecraft.class)
public abstract class ReplayResourceReloadMixin {
    /** Official1.21.11 common manual/recovery overload, before repository/openAllSelected/createReload. */
    @Inject(method="reloadResourcePacks(ZLnet/minecraft/client/Minecraft$GameLoadCookie;)Ljava/util/concurrent/CompletableFuture;",at=@At("HEAD"))
    private void expertpvp$beforeResourceReload(CallbackInfoReturnable<CompletableFuture<Void>> callback){
        ReplayReloadObserver.beforeReload((Minecraft)(Object)this);
    }
}
