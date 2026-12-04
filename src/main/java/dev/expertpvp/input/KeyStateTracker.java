package dev.expertpvp.input;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;

public final class KeyStateTracker {
    public final boolean[] down = new boolean[9];
    public final String[] labels = new String[9];
    private KeyMapping[] mappings;
    private final String[] bindings = new String[9];

    public void update(Minecraft mc) {
        if (mappings == null) mappings = new KeyMapping[]{mc.options.keyUp, mc.options.keyLeft, mc.options.keyDown, mc.options.keyRight,
            mc.options.keyJump, mc.options.keyShift, mc.options.keySprint, mc.options.keyAttack, mc.options.keyUse};
        boolean available = mc.player != null && mc.screen == null && mc.isWindowActive();
        for (int i = 0; i < mappings.length; i++) {
            down[i] = available && mappings[i].isDown();
            String binding = mappings[i].saveString();
            if (!binding.equals(bindings[i]) || labels[i] == null) {
                labels[i] = mappings[i].getTranslatedKeyMessage().getString();
                if (binding.endsWith(".shift")) labels[i] = binding.contains("right") ? "RShift" : "Shift";
                if (binding.endsWith(".control")) labels[i] = binding.contains("right") ? "RCtrl" : "Ctrl";
                bindings[i] = binding;
            }
        }
    }

    public void clear() { java.util.Arrays.fill(down, false); }
}
