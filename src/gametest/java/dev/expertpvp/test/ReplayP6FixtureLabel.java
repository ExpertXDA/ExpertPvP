package dev.expertpvp.test;

import dev.expertpvp.screens.ReplayPlayerScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import java.nio.file.Path;
import java.util.*;

/** Native test-only label bound to the actual managed copy of a synthetic stress fixture. */
public final class ReplayP6FixtureLabel {
    private static final Map<ReplayPlayerScreen,Path> SOURCES=new WeakHashMap<>();
    private ReplayP6FixtureLabel(){}
    public static void register(ReplayPlayerScreen screen,Path managed){if(!Boolean.getBoolean("expertpvp.replayP6Stress"))throw new IllegalStateException("P6 stress label outside test actor");SOURCES.put(screen,managed.toAbsolutePath().normalize());}
    public static void clear(){SOURCES.clear();}
    public static void render(GuiGraphics gui){
        if(!Boolean.getBoolean("expertpvp.replayP6Stress"))return;var mc=Minecraft.getInstance();if(!(mc.screen instanceof ReplayPlayerScreen screen))return;
        var expected=SOURCES.get(screen);if(expected==null||screen.controller().info().isEmpty()||!screen.controller().info().orElseThrow().path().equals(expected))return;
        gui.pose().pushMatrix();try{gui.pose().identity();int y=screen.height-13;gui.fill(10,y,screen.width-10,y+12,0xEF08111A);gui.drawString(mc.font,"QA SYNTHETIC RECORDING · managed P6 stress fixture",14,y+2,0xFFFFD59A,false);}finally{gui.pose().popMatrix();}
    }
}
