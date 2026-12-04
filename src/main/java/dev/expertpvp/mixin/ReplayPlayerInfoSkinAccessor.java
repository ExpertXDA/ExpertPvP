package dev.expertpvp.mixin;

import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.world.entity.player.PlayerSkin;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import java.util.function.Supplier;

@Mixin(PlayerInfo.class)
public interface ReplayPlayerInfoSkinAccessor {
    /** Read-only. A null lookup must never be initialized for a replay. */
    @Accessor("skinLookup") Supplier<PlayerSkin> expertpvp$existingSkinLookup();
}
