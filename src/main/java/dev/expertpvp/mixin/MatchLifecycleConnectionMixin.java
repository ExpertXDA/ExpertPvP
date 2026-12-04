package dev.expertpvp.mixin;

import dev.expertpvp.core.ExpertPvPClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Passive actual close signal, including local menu exit. Never changes or cancels connection behavior. */
@Mixin(ClientPacketListener.class)
public abstract class MatchLifecycleConnectionMixin {
    @Inject(method="close",at=@At("HEAD"))
    private void expertpvp$playConnectionClosing(CallbackInfo callback){
        var app=ExpertPvPClient.instance();if(app==null||!Minecraft.getInstance().isSameThread())return;
        try{app.playConnectionClosing((ClientPacketListener)(Object)this);}
        catch(RuntimeException failure){ExpertPvPClient.LOGGER.warn("Match observation during connection close: {}",failure.toString());}
    }
}
