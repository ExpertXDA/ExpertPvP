package dev.expertpvp.test.mixin;

import dev.expertpvp.test.ReplayP6FixtureLabel;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Screen.class)
public abstract class ReplayP6FixtureLabelMixin {
    @Inject(method="render",at=@At("RETURN"))
    private void expertpvp$p6SyntheticLabel(GuiGraphics gui,int x,int y,float delta,CallbackInfo ci){ReplayP6FixtureLabel.render(gui);}
}
