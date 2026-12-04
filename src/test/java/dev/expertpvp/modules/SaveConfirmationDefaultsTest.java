package dev.expertpvp.modules;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class SaveConfirmationDefaultsTest {
    @TempDir Path directory;
    @Test void additiveSaveConfirmationDefaultsTrueWhenExistingSchemaOneOmitsField()throws Exception{
        Path file=directory.resolve("modules.json");String existing="{\"schemaVersion\":1,\"analyticsEnabled\":false,\"recordingEnabled\":false,\"askBeforeExport\":false,\"offerAnonymization\":false}";Files.writeString(file,existing);
        try(var manager=new ModuleSettingsManager(directory,message->fail(message))){var settings=manager.get();assertTrue(settings.askBeforeSave);assertFalse(settings.askBeforeExport);assertFalse(settings.offerAnonymization);assertFalse(settings.analyticsEnabled);assertFalse(settings.recordingEnabled);assertFalse(manager.writerStarted());assertEquals(existing,Files.readString(file));var copy=ModuleSettingsManager.copy(settings);copy.askBeforeSave=false;assertTrue(manager.get().askBeforeSave);assertFalse(copy.askBeforeSave);}
        assertEquals(existing,Files.readString(file));
    }
    @Test void saveAndExportChoicesPersistIndependentlyWithoutEnablingCollection()throws Exception{
        try(var manager=new ModuleSettingsManager(directory,message->fail(message))){var next=manager.get();next.askBeforeSave=false;next.askBeforeExport=true;manager.apply(next).get(5,TimeUnit.SECONDS);next.askBeforeSave=true;assertFalse(manager.get().askBeforeSave);}
        try(var restarted=new ModuleSettingsManager(directory,message->fail(message))){assertFalse(restarted.get().askBeforeSave);assertTrue(restarted.get().askBeforeExport);assertFalse(restarted.get().analyticsEnabled);assertFalse(restarted.get().recordingEnabled);assertFalse(restarted.writerStarted());}
    }
}
