package dev.expertpvp.mixin;

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(AbstractContainerScreen.class)
public interface ContainerBoundsAccessor {
    @Accessor("leftPos") int expertpvp$left();
    @Accessor("topPos") int expertpvp$top();
    @Accessor("imageWidth") int expertpvp$width();
    @Accessor("imageHeight") int expertpvp$height();
    @Accessor("hoveredSlot") Slot expertpvp$hoveredSlot();
}
