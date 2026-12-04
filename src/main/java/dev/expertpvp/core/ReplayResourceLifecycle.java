package dev.expertpvp.core;

import dev.expertpvp.replay.p0.ReplayScreen;
import dev.expertpvp.replay.diagnostic.ReplayDiagnosticScreen;
import dev.expertpvp.screens.ReplayPlayerScreen;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;

/** Each replay viewport owns GPU resources tied to the active client resource packs. */
final class ReplayResourceLifecycle {
    private ReplayResourceLifecycle() { }

    public static void install() {
        ResourceLoader.get(PackType.CLIENT_RESOURCES).registerReloader(
            Identifier.fromNamespaceAndPath("expertpvp", "replay_p0_lifecycle"),
            (ResourceManagerReloadListener) manager -> {
                ReplayScreen.onResourceReload();
                ReplayDiagnosticScreen.onResourceReload();
                ReplayPlayerScreen.onResourceReload();
            });
    }
}
