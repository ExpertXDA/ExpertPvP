package dev.expertpvp.test.p6.shared.mixin;

import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Same narrow native input seam in both QA artifacts; no gameplay callbacks are manufactured. */
@Mixin(MouseHandler.class)
public interface ReplayP6MouseAccess {
    @Invoker("onButton") void p6$button(long window,MouseButtonInfo input,int action);
}
