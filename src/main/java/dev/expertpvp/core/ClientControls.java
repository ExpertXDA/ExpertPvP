package dev.expertpvp.core;

import com.mojang.blaze3d.platform.InputConstants;
import dev.expertpvp.config.ConfigManager;
import dev.expertpvp.music.MusicArt;
import dev.expertpvp.screens.HudEditorScreen;
import dev.expertpvp.screens.MusicScreen;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;

final class ClientControls {
    private final ExpertPvPClient app;
    private final KeyMapping settings, editor, record, marker, music, pause, next, previous;
    private boolean migrated;

    ClientControls(ExpertPvPClient app) {
        this.app = app;
        var category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("expertpvp", "controls"));
        settings = register(category, "settings", GLFW.GLFW_KEY_F6);
        editor = register(category, "editor", GLFW.GLFW_KEY_F7);
        record = register(category, "record", GLFW.GLFW_KEY_F9);
        marker = register(category, "marker", GLFW.GLFW_KEY_F10);
        music = register(category, "music", GLFW.GLFW_KEY_M);
        pause = register(category, "music.pause", GLFW.GLFW_KEY_UNKNOWN);
        next = register(category, "music.next", GLFW.GLFW_KEY_UNKNOWN);
        previous = register(category, "music.previous", GLFW.GLFW_KEY_UNKNOWN);
    }

    private static KeyMapping register(KeyMapping.Category category, String id, int key) {
        return KeyBindingHelper.registerKeyBinding(new KeyMapping("key.expertpvp." + id, InputConstants.Type.KEYSYM, key, category));
    }

    void tick(Minecraft client) {
        migrate(client);
        var media = app.music();
        boolean enabled = app.config().get().musicEnabled;
        media.tick(enabled);
        if (!enabled && !(client.screen instanceof MusicScreen) && !(client.screen instanceof HudEditorScreen)) {
            MusicArt.clear();
        }
        dispatch(client, music, () -> client.setScreen(new MusicScreen(null, app)));
        dispatch(client, pause, () -> {
            var track = media.view().track();
            if (track != null) media.command(track.state().equals("Playing") ? "pause" : "play");
        });
        dispatch(client, next, () -> media.command("next"));
        dispatch(client, previous, () -> media.command("previous"));
        dispatch(client, settings, app::openSettings);
        dispatch(client, editor, app::openEditor);
        dispatch(client, record, () -> {
            if (app.recorder().active()) app.finishRecording(true);
            else app.beginRecording(null);
        });
        dispatch(client, marker, () -> app.recorder().marker());
    }

    String recordLabel() { return record.getTranslatedKeyMessage().getString(); }
    String markerLabel() { return marker.getTranslatedKeyMessage().getString(); }

    // Drain queued presses, including those received while a screen owns input.
    private static void dispatch(Minecraft client, KeyMapping key, Runnable action) {
        while (key.consumeClick()) {
            if (client.screen == null) action.run();
        }
    }

    private void migrate(Minecraft client) {
        if (migrated) return;
        migrated = true;
        var file = app.config().directory().resolve("keybindings-v2.json");
        if (Files.exists(file)) return;
        try {
            boolean settingsChanged = replaceLegacyKey(settings, "key.keyboard.right.shift", GLFW.GLFW_KEY_F6);
            boolean editorChanged = replaceLegacyKey(editor, "key.keyboard.f8", GLFW.GLFW_KEY_F7);
            if (settingsChanged || editorChanged) {
                KeyMapping.resetMapping();
                client.options.save();
            }
            ConfigManager.atomicWrite(file, "{\"revision\":2}");
        } catch (IOException failure) {
            ExpertPvPClient.LOGGER.warn("Keybinding migration: {}", failure.toString());
        }
    }

    private static boolean replaceLegacyKey(KeyMapping binding, String oldKey, int newKey) {
        if (!binding.saveString().equals(oldKey)) return false;
        binding.setKey(InputConstants.Type.KEYSYM.getOrCreate(newKey));
        return true;
    }
}
