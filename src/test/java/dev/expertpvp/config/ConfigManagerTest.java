package dev.expertpvp.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class ConfigManagerTest {
    @TempDir Path dir;
    @Test void firstRunRoundTripAndMissingDefaults() throws Exception {
        try(var manager=new ConfigManager(dir,s->{})) {
            assertTrue(Files.exists(dir.resolve("config.json")));
            ClientConfig c=manager.get();c.keySize=31;c.widgets.get("armor").opacity=.55f;
            manager.apply(c);
        }
        try(var manager=new ConfigManager(dir,s->{})) {
            assertEquals(31,manager.get().keySize);
            assertEquals(.55f,manager.get().widgets.get("armor").opacity);
        }
        Files.writeString(dir.resolve("partial.json"),"{\"schemaVersion\":1,\"hudEnabled\":false}");
        var partial=ConfigManager.read(dir.resolve("partial.json"));
        assertFalse(partial.hudEnabled);assertEquals(ClientConfig.WIDGETS.length,partial.widgets.size());assertEquals(20,partial.keySize);
    }
    @Test void malformedConfigBackedUpAndRecovered() throws Exception {
        Files.writeString(dir.resolve("config.json"),"{broken");
        try(var manager=new ConfigManager(dir,s->{})) {
            assertTrue(manager.get().hudEnabled);assertFalse(manager.lastError().isBlank());
        }
        try(var files=Files.list(dir.resolve("backups"))){assertEquals(1,files.count());}
        assertEquals(ClientConfig.WIDGETS.length,ConfigManager.read(dir.resolve("config.json")).widgets.size());
    }
    @Test void migrationBacksUpOriginalBeforeWriting() throws Exception {
        String original="{\"keySize\":27}";Files.writeString(dir.resolve("config.json"),original);
        try(var manager=new ConfigManager(dir,s->{})) {assertEquals(27,manager.get().keySize);}
        try(var files=Files.list(dir.resolve("backups"))){assertEquals(original,Files.readString(files.findFirst().orElseThrow()));}
        assertEquals(ClientConfig.SCHEMA,ConfigManager.readObject(dir.resolve("config.json")).get("schemaVersion").getAsInt());
    }
    @Test void futureFormatNeverOverwritten() throws Exception {
        String original="{\"schemaVersion\":999,\"futureField\":\"preserve\"}";
        Files.writeString(dir.resolve("config.json"),original);
        try(var manager=new ConfigManager(dir,s->{})){manager.get().keySize=30;manager.save();}
        assertEquals(original,Files.readString(dir.resolve("config.json")));
    }
    @Test void hostileFieldsAreClampedAndNullsRepaired() throws Exception {
        Files.writeString(dir.resolve("bad.json"),"""
            {"theme":"invalid","cpsWindow":-100,"duelVolume":99,"keySize":999,"widgets":{
              "health":{"scale":0,"opacity":-1,"x":9000,"anchor":null,"visibility":null},"armor":null}}
            """);
        ClientConfig c=ConfigManager.read(dir.resolve("bad.json"));
        assertEquals(ClientConfig.Theme.EXPERT_GLASS,c.theme);assertEquals(.25,c.cpsWindow);
        assertEquals(1,c.duelVolume);assertEquals(40,c.keySize);assertEquals(ClientConfig.WIDGETS.length,c.widgets.size());
        assertEquals(.5f,c.widgets.get("health").scale);assertEquals(.1f,c.widgets.get("health").opacity);
        assertNotNull(c.widgets.get("armor"));assertNotNull(c.widgets.get("health").anchor);
    }
    @Test void nullAndOversizeProfilesRejected() throws Exception {
        Path path=dir.resolve("bad.json");Files.writeString(path,"null");
        assertThrows(java.io.IOException.class,()->ConfigManager.read(path));
        Files.writeString(path," ".repeat((int)ConfigManager.MAX_BYTES+1));
        assertThrows(java.io.IOException.class,()->ConfigManager.read(path));
    }
    @Test void profileImportExportAndUpdatePreserveCustomProfiles() throws Exception {
        try(var manager=new ConfigManager(dir,s->{})) {
            var profiles=new ProfileManager(manager);
            ClientConfig c=new ClientConfig();c.accent=0xFF0000;
            profiles.save("custom",c);Path exported=profiles.export("custom",c);
            assertEquals(0xFF0000,profiles.importFile(exported).accent);
            new ProfileManager(manager);
            assertTrue(profiles.list().contains("custom"));assertEquals(0xFF0000,profiles.load("custom").accent);
            assertThrows(java.io.IOException.class,()->profiles.save("../escape",c));
            assertThrows(java.io.IOException.class,()->profiles.load(".."));
            Files.writeString(dir.resolve("profiles/custom.json"),"invalid");
            assertThrows(java.io.IOException.class,()->profiles.load("custom"));
            assertEquals(0xFF0000,c.accent);
        }
    }
}
