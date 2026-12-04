package dev.expertpvp.test.mixin;

import dev.expertpvp.test.ReplayP4FixtureLabel;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Screen.class)
public abstract class ReplayP4FixtureLabelMixin {
    @Inject(method="render",at=@At("RETURN"))
    private void expertpvp$actualFixtureProvenance(GuiGraphics gui,int mouseX,int mouseY,float partialTick,CallbackInfo ci){ReplayP4FixtureLabel.render(gui);}
}
