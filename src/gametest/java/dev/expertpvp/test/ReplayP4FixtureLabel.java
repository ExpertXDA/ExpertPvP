package dev.expertpvp.test;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import dev.expertpvp.screens.ReplayPlayerScreen;
import java.nio.file.Path;
import java.util.Map;
import java.util.WeakHashMap;

/** Test-mod-only visible provenance, drawn by the native GUI; never edits a captured PNG. */
public final class ReplayP4FixtureLabel {
    private static final Map<ReplayPlayerScreen,Path> sources=new WeakHashMap<>();
    private ReplayP4FixtureLabel() { }
    public static void register(ReplayPlayerScreen screen,Path file){
        if(!Boolean.getBoolean("expertpvp.replayP4Player"))throw new IllegalStateException("Synthetic label requires its test entrypoint property");
        String name=file.getFileName().toString();
        if(!name.equals(ReplayP4SyntheticRecording.RECORDING+".eprj")&&!name.equals(ReplayP4SyntheticRecording.MISSING_RECORDING+".eprj")&&!name.equals(ReplayP4SyntheticRecording.LARGE_RECORDING+".eprj"))throw new IllegalArgumentException("Only the explicitly owned synthetic fixture may receive this test label");
        sources.put(screen,file.toAbsolutePath().normalize());
    }
    public static void clear(){sources.clear();}
    public static void render(GuiGraphics gui){
        if(!Boolean.getBoolean("expertpvp.replayP4Player")||sources.isEmpty())return;
        Minecraft mc=Minecraft.getInstance();
        if(!(mc.screen instanceof ReplayPlayerScreen screen))return;
        Path expected=sources.get(screen);if(expected==null)return;
        if(screen.controller().info().isPresent()&&!screen.controller().info().orElseThrow().path().equals(expected))return;
        gui.pose().pushMatrix();
        try{
            gui.pose().identity();int y=mc.screen.height-13;
            gui.fill(10,y,mc.screen.width-10,y+12,0xE008111A);
            gui.drawString(mc.font,"QA SYNTHETIC RECORDING · player fixture",14,y+2,0xFFFFD59A,false);
        }finally{gui.pose().popMatrix();}
    }
}
