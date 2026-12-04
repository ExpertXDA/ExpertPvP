package dev.expertpvp.test.mixin;

import dev.expertpvp.test.ReplayP5FixtureLabel;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Screen.class)
public abstract class ReplayP5FixtureLabelMixin {
    @Inject(method="render",at=@At("RETURN"))
    private void expertpvp$p5Fixture(GuiGraphics graphics,int x,int y,float delta,CallbackInfo ci){ReplayP5FixtureLabel.render(graphics);}
}
