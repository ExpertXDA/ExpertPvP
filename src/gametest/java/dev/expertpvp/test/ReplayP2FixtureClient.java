package dev.expertpvp.test;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;

/** Only avoids a missing-native-renderer crash; replay diagnostic must show its own explicit common fallback. */
public final class ReplayP2FixtureClient implements ClientModInitializer {
    @Override public void onInitializeClient() {
        if (!Boolean.getBoolean("expertpvp.replayP2")) return;
        if (ReplayP2FixtureMod.unsupported == null) throw new IllegalStateException("P2 test EntityType was not registered before registry freeze");
        EntityRendererRegistry.register(ReplayP2FixtureMod.unsupported, context ->
                new EntityRenderer<ReplayP2FixtureMod.UnsupportedEntity, EntityRenderState>(context) {
                    @Override public EntityRenderState createRenderState() { return new EntityRenderState(); }
                });
    }
}
