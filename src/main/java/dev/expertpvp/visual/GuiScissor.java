package dev.expertpvp.visual;

import dev.expertpvp.mixin.GuiGraphicsAccessor;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.ScreenRectangle;

/** Captures vanilla's already-transformed, nested scissor. It never changes the GUI stack. */
public final class GuiScissor {
    private GuiScissor() { }

    public static ScreenRectangle capture(GuiGraphics graphics) {
        return ((GuiGraphicsAccessor) graphics).expertpvp$scissorStack().peek();
    }

    public static ScreenRectangle bounds(ScreenRectangle geometry, ScreenRectangle clip) {
        return geometry == null || clip == null ? geometry : geometry.intersection(clip);
    }
}
