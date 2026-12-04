package dev.expertpvp.core;

import dev.expertpvp.hud.HudElement;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

public final class ModuleRegistry {
    private final Map<String, HudElement> elements = new LinkedHashMap<>();
    public void register(HudElement element) {
        if (elements.putIfAbsent(element.id(), element) != null) throw new IllegalArgumentException("Duplicate HUD: " + element.id());
    }
    public HudElement get(String id) { return elements.get(id); }
    public Collection<HudElement> all() { return elements.values(); }
}
