package dev.expertpvp.duel;

import dev.expertpvp.config.ClientConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import java.util.function.Supplier;

public final class DuelNotificationService {
    private final Supplier<ClientConfig> config;
    private final dev.expertpvp.visual.DuelPulse pulse;
    private volatile int emitted;
    private int attempted;
    private int triggered;
    public int triggered(){return triggered;}
    private volatile String lastResult="NOT_STARTED";
    public DuelNotificationService(Supplier<ClientConfig> config) { this(config,null); }
    public DuelNotificationService(Supplier<ClientConfig> config,dev.expertpvp.visual.DuelPulse pulse) { this.config = config;this.pulse=pulse; }
    public int emitted() { return emitted; }
    public int attempted(){return attempted;}
    public String lastResult(){return lastResult;}
    public void play() {
        var options=new ServerDuelProfile.Notification();options.tone=config.get().duelSound;options.visual=false;
        play(options);
    }
    public void play(DuelDetector.Alert alert){play(alert.server().notification);}
    public void play(ServerDuelProfile.Notification options) {
        ClientConfig c = config.get();
        if (!c.duelEnabled) return;
        if(options.visual||options.sound)triggered++;
        if(options.visual&&pulse!=null)pulse.start(options);
        if(!options.sound||options.volume<=0){lastResult="SILENT";return;}
        SoundEvent sound = switch (options.tone) {
            case CHIME -> SoundEvents.NOTE_BLOCK_CHIME.value();
            case BELL -> SoundEvents.BELL_BLOCK;
            case PLING -> SoundEvents.NOTE_BLOCK_PLING.value();
            case SOFT_PING, GLASS_CALL, READY_SWEEP, LOW_PULSE, ARENA_STRIKE, BATTLE_DRUM, ENERGY_SURGE, ROUND_FANFARE -> SoundEvent.createVariableRangeEvent(
                    net.minecraft.resources.Identifier.fromNamespaceAndPath("expertpvp","duel."+options.tone.name().toLowerCase(java.util.Locale.ROOT)));
        };
        attempted++;
        var mc=Minecraft.getInstance();var instance=SimpleSoundInstance.forUI(sound,1);
        if(instance.resolve(mc.getSoundManager())==null){lastResult="UNAVAILABLE";return;}
        var resource=mc.getResourceManager().getResource(instance.getSound().getPath());
        if(resource.isEmpty()){lastResult="UNAVAILABLE";return;}
        IndependentNotificationAudio.play(resource.get(),options.pitch,options.volume,status->{lastResult=status;if(status.equals("STARTED"))emitted++;});
    }
}
