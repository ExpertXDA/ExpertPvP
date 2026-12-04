package dev.expertpvp.test;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

/** Explicit test provenance overlay; it never supplies geometry or production state. */
public final class ReplayP5FixtureLabel {
    public static volatile boolean synthetic;
    private ReplayP5FixtureLabel(){}
    public static void render(GuiGraphics gui){if(!Boolean.getBoolean("expertpvp.replayP5Storage")||!synthetic)return;var mc=Minecraft.getInstance();gui.drawCenteredString(mc.font,"QA_SYNTHETIC_RECORDING · прерванный P1 fixture",mc.getWindow().getGuiScaledWidth()/2,2,0xFFFFD36F);}
}
