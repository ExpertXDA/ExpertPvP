package dev.expertpvp.replay.render.resources;

import dev.expertpvp.mixin.ReplayEquipmentAssetsAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.model.EquipmentClientInfo;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.equipment.EquipmentAsset;
import java.util.*;

/** Owner-only extraction of selected immutable native resource metadata per resource generation. */
public final class ReplayEquipmentResources {
    private ReplayEquipmentResources() { }

    public static Map<ResourceKey<EquipmentAsset>, EquipmentClientInfo> snapshot(Set<ResourceKey<EquipmentAsset>> selected) {
        if (selected.size() > 256) throw new IllegalArgumentException("Equipment asset selection cap256");
        Minecraft mc = Minecraft.getInstance();
        if (!mc.isSameThread()) throw new IllegalStateException("Equipment resource snapshot belongs to render owner");
        var assets = ((ReplayEquipmentAssetsAccessor) mc.getEntityRenderDispatcher()).expertpvp$equipmentAssets();
        var result = new LinkedHashMap<ResourceKey<EquipmentAsset>, EquipmentClientInfo>();
        int totalLayers = 0;
        for (var key : selected) {
            EquipmentClientInfo original = assets.get(Objects.requireNonNull(key));
            var layers = new EnumMap<EquipmentClientInfo.LayerType, List<EquipmentClientInfo.Layer>>(EquipmentClientInfo.LayerType.class);
            for (var entry : original.layers().entrySet()) {
                if (entry.getValue().size() > 32 || (totalLayers += entry.getValue().size()) > 512)
                    throw new IllegalArgumentException("Selected equipment resource layer cap");
                layers.put(entry.getKey(), List.copyOf(entry.getValue()));
            }
            result.put(key, new EquipmentClientInfo(Map.copyOf(layers)));
        }
        return Map.copyOf(result);
    }
}
