package dev.expertpvp.replay.render.resources;

import dev.expertpvp.replay.diagnostic.ReplayDiagnosticScreen;
import dev.expertpvp.replay.p0.ReplayScreen;
import dev.expertpvp.screens.ReplayPlayerScreen;
import net.minecraft.client.Minecraft;
import org.slf4j.LoggerFactory;
import java.util.List;

/** Passive early resource-lifecycle observer; changes only owned view/reader lifecycle and ordinary UI. */
public final class ReplayReloadObserver {
    private static final ReplayReloadLifecycle LIFECYCLE=new ReplayReloadLifecycle(
        List.of(ReplayScreen::onResourceReload,ReplayDiagnosticScreen::onResourceReload,ReplayPlayerScreen::onResourceReload),
        failure->LoggerFactory.getLogger("ExpertReplay").error("Owned viewer close during resource reload failed",failure));
    private ReplayReloadObserver(){}
    public static long generation(){return LIFECYCLE.generation();}
    public static long closeFailures(){return LIFECYCLE.closeFailures();}
    public static void beforeReload(Minecraft minecraft){
        LIFECYCLE.invalidate();
        if(minecraft.isSameThread())LIFECYCLE.closeViews();else minecraft.execute(LIFECYCLE::closeViews);
    }
}
