package dev.expertpvp.duel;

import dev.expertpvp.config.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

final class DuelProfileSchemaTest {
    @TempDir Path directory;
    @Test void schema1MigrationBacksUpAndPreservesRuleIdsAndNotificationPreferences()throws Exception{
        DuelProfiles data=DuelProfiles.defaults(new ClientConfig());var json=ConfigManager.JSON.toJsonTree(data).getAsJsonObject();json.addProperty("schemaVersion",1);
        var profile=json.getAsJsonArray("servers").get(0).getAsJsonObject();profile.remove("profileVersion");String ruleId=profile.getAsJsonArray("rules").get(0).getAsJsonObject().get("id").getAsString();
        profile.getAsJsonObject("notification").addProperty("volume",.27f);Files.writeString(directory.resolve("duel-servers.json"),ConfigManager.JSON.toJson(json));
        try(DuelWorkspace workspace=new DuelWorkspace(directory,new ClientConfig(),message->fail(message))){
            assertEquals(2,workspace.config().schemaVersion);assertEquals(1,workspace.config().servers.getFirst().profileVersion);
            assertEquals(ruleId,workspace.config().servers.getFirst().rules.getFirst().id);assertEquals(.27f,workspace.config().servers.getFirst().notification.volume);
            try(var backups=Files.list(directory.resolve("backups"))){assertEquals(1,backups.count());}
        }
        assertEquals(2,ConfigManager.readObject(directory.resolve("duel-servers.json")).get("schemaVersion").getAsInt());
    }
    @Test void onlyDetectionEditsAdvanceProfileVersion()throws Exception{
        try(DuelWorkspace workspace=new DuelWorkspace(directory,new ClientConfig(),message->fail(message))){
            int originalVersion=workspace.config().servers.getFirst().profileVersion;
            DuelProfiles style=DuelWorkspace.copy(workspace.config());style.servers.getFirst().notification.volume=.3f;workspace.apply(style);assertEquals(originalVersion,workspace.config().servers.getFirst().profileVersion);
            DuelProfiles detection=DuelWorkspace.copy(workspace.config());detection.servers.getFirst().rules.getFirst().pattern="Another own queue phrase";workspace.apply(detection);assertEquals(originalVersion+1,workspace.config().servers.getFirst().profileVersion);
            assertEquals(.3f,workspace.config().servers.getFirst().notification.volume);
        }
    }
    @Test void futureSchemaRemainsByteForByteUntouched()throws Exception{
        String future="{\"schemaVersion\":900,\"servers\":[]}";Path file=directory.resolve("duel-servers.json");Files.writeString(file,future);
        try(DuelWorkspace workspace=new DuelWorkspace(directory,new ClientConfig(),message->{})){assertThrows(java.io.IOException.class,()->workspace.apply(DuelProfiles.defaults(new ClientConfig())));}
        assertEquals(future,Files.readString(file));
    }
}
