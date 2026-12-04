package dev.expertpvp.core;

import net.fabricmc.api.ClientModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import dev.expertpvp.config.*;
import dev.expertpvp.duel.*;
import dev.expertpvp.hud.HudManager;
import dev.expertpvp.input.*;
import dev.expertpvp.screens.*;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

public final class ExpertPvPClient implements ClientModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("ExpertPvP");
    private static ExpertPvPClient instance;
    private ConfigManager config;
    private ProfileManager profiles;
    private dev.expertpvp.modules.ModuleSettingsManager moduleSettings;
    private dev.expertpvp.modules.MatchModuleCoordinator matchModules;
    private EventCoordinator events;
    private dev.expertpvp.appearance.AppearanceManager appearance;
    private boolean legacyConfigExisted;
    private ReplayUiCoordinator replayUi;
    private dev.expertpvp.replay.storage.ByteBudget replayBudget;
    private dev.expertpvp.replay.storage.library.ReplayStorageService replayStorage;
    private dev.expertpvp.modules.ManagedRecordingStorage recordingStorage;
    private dev.expertpvp.replay.storage.transport.ReplayTransferService replayTransfers;
    private HudManager hud;
    private final dev.expertpvp.awareness.CombatHudOverlay combatHud=new dev.expertpvp.awareness.CombatHudOverlay();
    public dev.expertpvp.awareness.CombatHudOverlay combatHud(){return combatHud;}
    private final dev.expertpvp.music.MusicService music=new dev.expertpvp.music.MusicService();
    public dev.expertpvp.music.MusicService music(){return music;}
    private final ClientState state = new ClientState();
    private final KeyStateTracker keys = new KeyStateTracker();
    private final ClickCounter clicks = new ClickCounter();
    private DuelNotificationService notifications;
    private DuelDetector duels;
    private DuelWorkspace duelWorkspace;
    private final DuelRecorder recorder=new DuelRecorder();
    private final dev.expertpvp.visual.DuelPulse pulse=new dev.expertpvp.visual.DuelPulse();
    private Screen recordingReturn;
    private long duelEventId;

    public static ExpertPvPClient instance() { return instance; }
    public static String version(){return FabricLoader.getInstance().getModContainer("expertpvp").orElseThrow().getMetadata().getVersion().getFriendlyString();}
    public ConfigManager config() { return config; }
    public ProfileManager profiles() { return profiles; }
    public dev.expertpvp.modules.ModuleSettingsManager moduleSettings(){return moduleSettings;}
    public dev.expertpvp.modules.MatchModuleCoordinator matchModules(){return matchModules;}
    public dev.expertpvp.appearance.AppearanceManager appearance(){return appearance;}
    public boolean legacyConfigExisted(){return legacyConfigExisted;}
    public ReplayUiCoordinator replayUi(){return replayUi;}
    public dev.expertpvp.replay.storage.ByteBudget replayBudget(){return replayBudget;}
    public dev.expertpvp.replay.storage.library.ReplayStorageService replayStorage(){return replayStorage;}
    public dev.expertpvp.modules.ManagedRecordingStorage recordingStorage(){return recordingStorage;}
    public dev.expertpvp.replay.storage.transport.ReplayTransferService replayTransfers(){return replayTransfers;}
    public HudManager hud() { return hud; }
    public ClientState state() { return state; }
    public KeyStateTracker keys() { return keys; }
    public ClickCounter clicks() { return clicks; }
    public DuelDetector duels() { return duels; }
    public DuelNotificationService notifications() { return notifications; }
    public DuelWorkspace duelWorkspace(){return duelWorkspace;}
    public DuelRecorder recorder(){return recorder;}
    public dev.expertpvp.visual.DuelPulse pulse(){return pulse;}

    @Override
    public void onInitializeClient() {
        instance = this;
        var configDirectory=FabricLoader.getInstance().getConfigDir().resolve("expertpvp");
        legacyConfigExisted=java.nio.file.Files.exists(configDirectory.resolve("config.json"));
        config = new ConfigManager(configDirectory, LOGGER::warn);
        appearance=new dev.expertpvp.appearance.AppearanceManager(configDirectory,LOGGER::warn);
        dev.expertpvp.visual.ThemeManager.install(appearance::get,()->duels==null||duels.server()==null?null:duels.server().id);
        moduleSettings=new dev.expertpvp.modules.ModuleSettingsManager(config.directory(),LOGGER::warn);
        replayBudget=new dev.expertpvp.replay.storage.ByteBudget(96L*1024*1024);
        replayStorage=new dev.expertpvp.replay.storage.library.ReplayStorageService(Minecraft.getInstance().gameDirectory.toPath().resolve("expertpvp/replays"),replayBudget);
        replayStorage.configureRetention(dev.expertpvp.replay.storage.library.ReplayRetention.Policy.from(moduleSettings.get()));
        recordingStorage=new dev.expertpvp.modules.ManagedRecordingStorage(replayStorage);
        replayTransfers=new dev.expertpvp.replay.storage.transport.ReplayTransferService(replayStorage,Minecraft.getInstance().gameDirectory.toPath().resolve("expertpvp/imported-combat"));
        try { profiles = new ProfileManager(config); }
        catch (java.io.IOException ex) { throw new IllegalStateException("Could not initialize ExpertPvP profiles", ex); }
        hud = new HudManager();
        dev.expertpvp.visual.LiquidGlass.initialize();
        ReplayResourceLifecycle.install();
        duelWorkspace=new DuelWorkspace(config.directory(),config.get(),LOGGER::warn);
        notifications = new DuelNotificationService(config::get,pulse);
        duels = new DuelDetector((DuelDetector.Alert alert)->notifications.play(alert), () -> config.get().duelEnabled,()->System.nanoTime()/1_000_000,dev.expertpvp.timeline.MatchTimeline::new);
        duels.configure(duelWorkspace.config());
        replayUi=new ReplayUiCoordinator(this);
        matchModules=dev.expertpvp.modules.ClientMatchModules.create(this);
        events=new EventCoordinator(this);events.register();
        LOGGER.info("ExpertPvP {}: client HUD and server notification studio loaded on Minecraft 1.21.11",version());
    }

    public void openSettings() {
        Minecraft mc=Minecraft.getInstance();
        mc.setScreen(new SettingsScreen(mc.screen,this));
    }
    public void openReplayLibrary(Screen parent){Minecraft.getInstance().setScreen(new ReplayLibraryScreen(parent,this));}
    public void openReplayImport(Screen parent){Minecraft.getInstance().setScreen(new ReplayTransferScreen(parent,this,ReplayTransferScreen.Mode.IMPORT,null));}
    public void openReplayExport(Screen parent,java.util.UUID viewId){Minecraft.getInstance().setScreen(new ReplayTransferScreen(parent,this,ReplayTransferScreen.Mode.EXPORT,viewId));}
    public void applyModuleSettings(dev.expertpvp.modules.ModuleSettings next){
        applyModuleSettingsAsync(next).exceptionally(failure->{LOGGER.warn("Module preferences: {}",failure.toString());return null;});
    }
    public java.util.concurrent.CompletableFuture<Void> applyModuleSettingsAsync(dev.expertpvp.modules.ModuleSettings next){
        var persisted=moduleSettings.apply(next);
        matchModules.applySettings(moduleSettings.get());
        replayStorage.configureRetention(dev.expertpvp.replay.storage.library.ReplayRetention.Policy.from(moduleSettings.get()));
        return persisted;
    }
    public void applyAppearance(dev.expertpvp.appearance.AppearanceState state){
        appearance.apply(state).exceptionally(failure->{LOGGER.warn("Appearance preferences: {}",failure.toString());return null;});
    }
    public void applyLegacyConfig(ClientConfig next){
        var old=config.get();var state=appearance.get();var patch=state.global();
        var colors=new java.util.EnumMap<dev.expertpvp.appearance.AppearanceState.Token,Integer>(dev.expertpvp.appearance.AppearanceState.Token.class);colors.putAll(patch.colors());
        if(old.accent!=next.accent)colors.put(dev.expertpvp.appearance.AppearanceState.Token.ACCENT1,0xFF000000|next.accent);
        if(old.secondaryAccent!=next.secondaryAccent)colors.put(dev.expertpvp.appearance.AppearanceState.Token.ACCENT2,0xFF000000|next.secondaryAccent);
        if(old.theme!=next.theme||old.accent!=next.accent||old.secondaryAccent!=next.secondaryAccent){
            var changed=new dev.expertpvp.appearance.AppearanceState.Patch(old.theme!=next.theme?next.theme:patch.theme(),colors,patch.gradient(),patch.cornerRadius(),patch.durationMs(),patch.easing());
            applyAppearance(state.withPatch(dev.expertpvp.appearance.AppearanceTarget.global(),changed));
        }
        config.apply(next);
    }
    public void openColorStudio(Screen parent,dev.expertpvp.appearance.AppearanceTarget target){
        Minecraft.getInstance().setScreen(new ColorStudioScreen(parent,config.get(),appearance.get(),target,state->{applyAppearance(state);if(parent instanceof SettingsScreen settings&&target.scope()==dev.expertpvp.appearance.AppearanceTarget.Scope.GLOBAL&&target.serverId()==null)settings.synchronizeGlobalAppearance(state);}));
    }
    public void openFirstRun(Screen parent,boolean repeat){
        if(duels.lifecycle().snapshot().active())return;
        var settings=moduleSettings.get();var session=dev.expertpvp.appearance.FirstRunCoordinator.begin(appearance.get(),config.get(),settings.analyticsEnabled,settings.recordingEnabled,repeat,
            new dev.expertpvp.appearance.FirstRunCoordinator.ReviewDraft(appearance.get().reviewOptions(),settings.autoOpenReview,settings.retention.name()));
        Minecraft.getInstance().setScreen(new FirstRunScreen(parent,config.get(),appearance.get(),session,()->previewSound(session.draft()),result->{
            if(result.repeat()&&!result.completed())return;
            applyAppearance(result.appearance());config.apply(result.config());
            var next=moduleSettings.get();next.analyticsEnabled=result.analyticsEnabled();next.recordingEnabled=result.recordingEnabled();next.autoOpenReview=result.autoOpenReview();
            next.retention=dev.expertpvp.modules.ModuleSettings.Retention.valueOf(result.retentionPolicy());
            if(result.completed()||result.skipped())next.onboardingCompletedVersion=version();applyModuleSettings(next);
        }));
    }
    public void playConnectionClosing(net.minecraft.client.multiplayer.ClientPacketListener listener){if(events!=null)events.connectionClosing(listener);}
    public void openEditor() {
        Minecraft mc=Minecraft.getInstance(); Screen parent=mc.screen;
        mc.setScreen(new HudEditorScreen(parent,this,config.get(),config::apply));
    }
    public boolean previewSound(ClientConfig draft){var preview=new DuelNotificationService(()->draft);preview.play();return preview.lastResult().equals("QUEUED")||preview.lastResult().equals("STARTED");}
    public String serverAddress(){
        var mc=Minecraft.getInstance();return mc.getCurrentServer()!=null?mc.getCurrentServer().ip:mc.level!=null?"singleplayer":"";
    }
    public void applyDuelProfiles(DuelProfiles next)throws java.io.IOException{duelWorkspace.apply(next);duels.configure(duelWorkspace.config());}
    public boolean beginRecording(Screen returnTo){
        var mc=Minecraft.getInstance();if(mc.player==null||recorder.active())return false;
        recordingReturn=returnTo;recorder.start(serverAddress(),mc.player.getName().getString());mc.setScreen(null);return true;
    }
    public void finishRecording(boolean open){
        if(!recorder.active())return;
        var data=recorder.stop("manual");duelWorkspace.saveRecording(data);
        if(open)openRecording(data);
    }
    public void openRecording(DuelRecording data){
        var studio=recordingReturn instanceof DuelStudioScreen existing?existing:new DuelStudioScreen(recordingReturn,this);
        studio.openTimeline(data);
    }
    public void openDuelStudio(Screen parent){Minecraft.getInstance().setScreen(new DuelStudioScreen(parent,this));}
    public void observeDuel(DuelEvent.Source source,String text,DuelEvent.Change change){
        updateDuelTeam();
        boolean active=recorder.active();recorder.observe(source,text,change);
        if(active&&!recorder.active())duelWorkspace.saveRecording(recorder.last());
        duels.observe(new DuelEvent(++duelEventId,System.nanoTime()/1_000_000,source,change,DuelText.clean(text)));
    }
    public void updateDuelTeam(){
        var player=Minecraft.getInstance().player;
        if(player==null||duels==null)return;
        var team=player.getTeam();
        duels.lifecycle().teamIdentity(team==null?java.util.List.of():java.util.List.of(team.getName(),team.getDisplayName().getString()));
    }
    public void previewNotification(ServerDuelProfile.Notification settings){
        var local=ConfigManager.copy(config.get());local.duelEnabled=true;
        new DuelNotificationService(()->local,pulse).play(settings);
    }
}
