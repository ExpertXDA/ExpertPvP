package dev.expertpvp.core;

import dev.expertpvp.awareness.CombatHudOverlay;
import dev.expertpvp.awareness.CombatWarnings;
import dev.expertpvp.awareness.NutritionHud;
import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.duel.DuelEvent;
import dev.expertpvp.duel.IndependentNotificationAudio;
import dev.expertpvp.music.MusicArt;
import dev.expertpvp.platform.Minecraft12111Adapter;
import dev.expertpvp.screens.GlassButton;
import dev.expertpvp.screens.HudEditorScreen;
import dev.expertpvp.screens.ReplayPlayerScreen;
import dev.expertpvp.screens.SettingsScreen;
import dev.expertpvp.visual.GlassRenderer;
import dev.expertpvp.visual.LiquidGlass;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.util.List;

public final class EventCoordinator {
    private final ExpertPvPClient app;
    private final CombatWarnings warnings = new CombatWarnings();
    private final Minecraft12111Adapter adapter = new Minecraft12111Adapter();
    private ClientControls controls;
    private long clientTickSequence;
    private ClientLevel lastLevel;
    private ClientPacketListener observedConnection;
    private long lastScoreboard;
    private List<String> scoreboard;

    public EventCoordinator(ExpertPvPClient app) { this.app = app; }

    public void register() {
        NutritionHud.register();
        controls = new ClientControls(app);
        ClientTickEvents.START_CLIENT_TICK.register(this::beginTick);
        ClientTickEvents.END_CLIENT_TICK.register(this::endTick);
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> shutdown());
        ClientPlayConnectionEvents.JOIN.register((listener, sender, client) -> joined(listener, client));
        ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> disconnected());
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> app.observeDuel(
            overlay ? DuelEvent.Source.ACTIONBAR : DuelEvent.Source.SYSTEM, message.getString(), DuelEvent.Change.APPEARED));
        registerRendering();
    }

    private void beginTick(Minecraft client) {
        ReplayPlayerScreen.pumpRetirements();
        app.matchModules().beginTick(++clientTickSequence);
        // A live transport during a level transition is still the same connection.
        if (observedConnection != null && client.level == null && client.getConnection() == null
            && !observedConnection.getConnection().isConnected()) {
            disconnected();
        }
        if (client.level != lastLevel) {
            boolean changed = lastLevel != null;
            lastLevel = client.level;
            if (changed && app.duels().lifecycle().snapshot().active()) {
                app.duels().lifecycle().levelChanged(null);
            }
        }
    }

    private void endTick(Minecraft client) {
        try {
            tick(client);
        } finally {
            app.matchModules().endTick();
            app.replayUi().tick();
        }
    }

    private void joined(ClientPacketListener listener, Minecraft client) {
        observedConnection = listener;
        clearPlayerState();
        lastScoreboard = 0;
        app.hud().resetMotion();
        var player = client.player;
        app.duels().lifecycle().connect(app.serverAddress(), player == null ? null : player.getUUID(),
            player == null ? "" : player.getName().getString());
    }

    private void disconnected() {
        observedConnection = null;
        if (app.recorder().active()) {
            app.duelWorkspace().saveRecording(app.recorder().stop("disconnect"));
        }
        app.combatHud().clear();
        warnings.clear();
        NutritionHud.clear();
        app.pulse().clear();
        app.duels().disconnect();
        clearPlayerState();
    }

    private void clearPlayerState() {
        app.state().clear();
        app.keys().clear();
        app.clicks().clear();
        scoreboard = null;
    }

    public void connectionClosing(ClientPacketListener listener) {
        if (listener == observedConnection || listener == Minecraft.getInstance().getConnection()) disconnected();
    }

    private void tick(Minecraft client) {
        controls.tick(client);
        long now = System.nanoTime() / 1_000_000;
        var config = app.config().get();
        var state = app.state();
        app.updateDuelTeam();
        adapter.update(client, state, config, now);
        warnings.tick(client, state, config, app.pulse().active());
        app.keys().update(client);
        if (client.player == null || client.screen != null || !client.isWindowActive()) app.clicks().clear();
        state.leftCps = app.clicks().cps(0, System.nanoTime(), config.cpsWindow);
        state.rightCps = app.clicks().cps(1, System.nanoTime(), config.cpsWindow);
        observeScoreboard(client, config, now);
    }

    private void observeScoreboard(Minecraft client, ClientConfig config, long now) {
        var server = app.duels().server();
        var modules = app.moduleSettings().effective(server == null ? null : server.id);
        boolean enabled = config.duelEnabled || modules.analyticsEnabled() || modules.recordingEnabled();
        if (!(app.recorder().active() || enabled && app.duels().supported()) || now - lastScoreboard < 250) return;
        lastScoreboard = now;
        var lines = adapter.scoreboard(client);
        if (scoreboard != null && !scoreboard.equals(lines)) {
            for (String line : scoreboard) {
                if (!lines.contains(line)) app.observeDuel(DuelEvent.Source.SCOREBOARD, line, DuelEvent.Change.DISAPPEARED);
            }
            for (String line : lines) {
                if (!scoreboard.contains(line)) app.observeDuel(DuelEvent.Source.SCOREBOARD, line, DuelEvent.Change.APPEARED);
            }
        }
        scoreboard = lines;
    }

    private void registerRendering() {
        HudElementRegistry.attachElementBefore(VanillaHudElements.CHAT, Identifier.fromNamespaceAndPath("expertpvp", "hud"),
            (graphics, delta) -> renderHud(graphics));
        HudElementRegistry.attachElementAfter(VanillaHudElements.CHAT, Identifier.fromNamespaceAndPath("expertpvp", "notification"),
            (graphics, delta) -> {
                if (Minecraft.getInstance().screen != null) return;
                var config = app.config().get();
                warnings.render(graphics, config, app.pulse().active(), -1);
                app.pulse().render(graphics, config);
                renderRecording(graphics, config);
            });
        ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
            ScreenEvents.afterRender(screen).register((shown, graphics, x, y, delta) -> {
                var config = app.config().get();
                app.combatHud().afterScreen(graphics, app, shown);
                if (CombatHudOverlay.supported(shown)) warnings.render(graphics, config, app.pulse().active(), -1);
                app.pulse().render(graphics, config);
            });
            if (screen instanceof TitleScreen) {
                Screens.getButtons(screen).add(new GlassButton(8, height - 34, 112, 20, Component.literal("ExpertPvP"),
                    () -> client.setScreen(new SettingsScreen(screen, app)), () -> app.config().get()));
            }
        });
    }

    private void renderHud(GuiGraphics graphics) {
        var client = Minecraft.getInstance();
        if (client.screen instanceof HudEditorScreen || client.screen instanceof SettingsScreen) return;
        app.hud().render(graphics, client, app.config().get(), app.state(), app.keys(), false);
        app.combatHud().beforeHud(graphics, app);
    }

    private void renderRecording(GuiGraphics graphics, ClientConfig config) {
        if (!app.recorder().active()) return;
        var font = Minecraft.getInstance().font;
        int width = Math.min(224, graphics.guiWidth() - 12);
        int x = (graphics.guiWidth() - width) / 2;
        GlassRenderer.panel(graphics, x, 5, width, 22, config.theme, .96f, config.accent, config.secondaryAccent, false);
        graphics.pose().pushMatrix();
        graphics.pose().translate(x + 7, 12);
        graphics.pose().scale(.72f, .72f);
        String text = I18n.get("expertpvp.duel.recording.live", app.recorder().current().rows.size(),
            controls.recordLabel(), controls.markerLabel());
        graphics.drawString(font, font.plainSubstrByWidth(text, (int) ((width - 12) / .72)), 0, 0, 0xffbaebff, false);
        graphics.pose().popMatrix();
    }

    private void shutdown() {
        app.music().close();
        MusicArt.clear();
        app.finishRecording(false);
        app.replayUi().close();
        app.appearance().close();
        app.matchModules().close();
        app.recordingStorage().close();
        app.moduleSettings().close();
        IndependentNotificationAudio.close();
        app.duelWorkspace().close();
        LiquidGlass.close();
        app.config().save();
        app.config().close();
    }
}
