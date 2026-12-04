package dev.expertpvp.modules;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.config.ConfigManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

final class ModuleSettingsManagerTest {
    @TempDir Path directory;
    @Test void missingConsentStaysOffWithoutCreatingAFileOrWriter(){
        Path absent=directory.resolve("not-created");
        try(var manager=new ModuleSettingsManager(absent,message->{})){
            assertFalse(manager.get().analyticsEnabled);assertFalse(manager.get().recordingEnabled);
            assertEquals(ModuleSettings.Retention.DELETE_AFTER_REVIEW,manager.get().retention);
            assertFalse(manager.writerStarted());assertFalse(Files.exists(absent));
        }
    }
    @Test void serverOverridesRemainIndependentAndCopiesCannotMutateConsent()throws Exception{
        try(var manager=new ModuleSettingsManager(directory,message->{})){
            var consent=manager.get();consent.analyticsEnabled=true;consent.recordingEnabled=true;
            var server=new ModuleSettings.ServerOverride();server.analyticsEnabled=false;consent.servers.put("manual",server);
            manager.apply(consent).get(5,TimeUnit.SECONDS);consent.recordingEnabled=false;server.recordingEnabled=false;
            assertEquals(new ModuleSettings.Effective(false,true,true),manager.effective("manual"));
            var copy=manager.get();copy.recordingEnabled=false;assertTrue(manager.effective("unknown").recordingEnabled());
        }
        try(var reloaded=new ModuleSettingsManager(directory,message->{})){
            assertEquals(new ModuleSettings.Effective(false,true,true),reloaded.effective("manual"));assertFalse(reloaded.writerStarted());
        }
    }
    @Test void actualHudPresetApplyCannotChangeModuleConsentOrItsFile()throws Exception{
        Path moduleFile=directory.resolve("modules.json");
        try(var modules=new ModuleSettingsManager(directory,message->{})){
            var consent=modules.get();consent.analyticsEnabled=true;modules.apply(consent).get(5,TimeUnit.SECONDS);
            byte[] before=Files.readAllBytes(moduleFile);
            try(var hud=new ConfigManager(directory,message->{})){
                var preset=new ClientConfig();preset.duelEnabled=false;ConfigManager.write(directory.resolve("visual-preset.json"),preset);
                hud.apply(ConfigManager.read(directory.resolve("visual-preset.json")));
            }
            assertTrue(modules.effective("manual").analyticsEnabled());assertFalse(modules.effective("manual").recordingEnabled());
            assertArrayEquals(before,Files.readAllBytes(moduleFile));
        }
    }
    @Test void futureSchemaIsPreservedAndCannotSilentlyEnableOrOverwrite()throws Exception{
        Path file=directory.resolve("modules.json");String original="{\"schemaVersion\":99,\"analyticsEnabled\":true,\"recordingEnabled\":true}";Files.writeString(file,original);
        try(var manager=new ModuleSettingsManager(directory,message->{})){
            assertFalse(manager.get().analyticsEnabled);assertFalse(manager.get().recordingEnabled);
            assertThrows(IllegalStateException.class,()->manager.apply(new ModuleSettings()));assertFalse(manager.writerStarted());
        }
        assertEquals(original,Files.readString(file));
    }
    @Test void explicitRecoveryPreservesMalformedSettingsBeforeApplyingNewConsent()throws Exception{
        String original="{\"schemaVersion\":1,\"recordingEnabled\":";Files.writeString(directory.resolve("modules.json"),original);
        try(var manager=new ModuleSettingsManager(directory,message->{})){
            assertFalse(manager.get().recordingEnabled);assertEquals(original,Files.readString(manager.file()));
            manager.apply(new ModuleSettings()).get(5,TimeUnit.SECONDS);
        }
        try(var stream=Files.list(directory)){
            Path backup=stream.filter(p->p.getFileName().toString().startsWith("modules.recovery-")).findFirst().orElseThrow();assertEquals(original,Files.readString(backup));
        }
    }
}
