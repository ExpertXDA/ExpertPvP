package dev.expertpvp.mixin;

import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import java.util.Map;

@Mixin(TextureManager.class)
public interface ReplayTextureCacheAccessor {
    /** Only selected-key get is used; no register/getTexture/loader or mutation is permitted. */
    @Accessor("byPath") Map<Identifier,AbstractTexture> expertpvp$registeredTextures();
}
