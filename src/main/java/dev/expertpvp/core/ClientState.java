package dev.expertpvp.core;

import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.ItemStack;
import java.util.List;

/** Updated on the client thread, local-player-only snapshots. Never holds other entities. */
public final class ClientState {
    public boolean present;
    public float health, maxHealth = 20, absorption, attack = 1;
    public int hunger = 20;
    public float saturation, lowestDurability = 1;
    public int ping = -1, fps;
    public double leftCps, rightCps;
    public int chatWidth,chatHeight;
    public final ItemStack[] armor = {ItemStack.EMPTY, ItemStack.EMPTY, ItemStack.EMPTY, ItemStack.EMPTY};
    public List<MobEffectInstance> effects = List.of();
    public void clear() {
        present = false; health = absorption = 0; maxHealth = 20; attack = 1; ping = -1;
        hunger=20; saturation=0; lowestDurability=1;
        leftCps = rightCps = 0; effects = List.of();
        chatWidth=chatHeight=0;
        java.util.Arrays.fill(armor, ItemStack.EMPTY);
    }
}
