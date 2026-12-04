package dev.expertpvp.mixin;

import dev.expertpvp.core.ExpertPvPClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MouseHandler.class)
public abstract class MouseInputMixin {
    @Inject(method="onButton",at=@At("HEAD"))
    private void expertpvp$countPhysicalPress(long window,MouseButtonInfo button,int action,CallbackInfo ci){
        var app=ExpertPvPClient.instance();var mc=Minecraft.getInstance();
        if(app!=null&&action==GLFW.GLFW_PRESS&&window==mc.getWindow().handle()&&mc.isWindowActive()
            &&mc.player!=null&&mc.screen==null)app.clicks().press(button.button(),System.nanoTime());
    }
}
