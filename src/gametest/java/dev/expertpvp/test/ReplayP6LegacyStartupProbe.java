package dev.expertpvp.test;

import dev.expertpvp.config.ConfigManager;
import dev.expertpvp.core.ExpertPvPClient;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

/** Captures startup values before Fabric's first-tick GameTest options reset. Never installed in benchmark mods. */
public final class ReplayP6LegacyStartupProbe implements ClientModInitializer {
    public record Snapshot(Map<String,String> bindings,String configJson,long capturedMonotonicNs,String optionsSha256,boolean clientOwner){public Snapshot{bindings=Map.copyOf(bindings);}}
    private static volatile Snapshot snapshot;
    private static volatile String failure="";
    public static Snapshot snapshot(){return snapshot;}
    public static String failure(){return failure;}
    @Override public void onInitializeClient(){
        if(!Boolean.getBoolean("expertpvp.replayP6Legacy"))return;
        ClientLifecycleEvents.CLIENT_STARTED.register(mc->{
            try{
                var bindings=new TreeMap<String,String>();for(var key:mc.options.keyMappings)bindings.put(key.getName(),key.saveString());
                byte[] options=Files.readAllBytes(mc.gameDirectory.toPath().resolve("options.txt"));
                snapshot=new Snapshot(bindings,ConfigManager.JSON.toJson(ExpertPvPClient.instance().config().get()),System.nanoTime(),HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(options)),mc.isSameThread());
            }catch(Throwable error){failure=error.toString();}
        });
    }
}
