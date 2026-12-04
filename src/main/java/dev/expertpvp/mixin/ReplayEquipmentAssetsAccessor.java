package dev.expertpvp.mixin;

import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.resources.model.EquipmentAssetManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Read-only resource bridge; never invokes the dispatcher or captures live entity render state. */
@Mixin(EntityRenderDispatcher.class)
public interface ReplayEquipmentAssetsAccessor {
    @Accessor("equipmentAssets") EquipmentAssetManager expertpvp$equipmentAssets();
}
