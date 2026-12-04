package dev.expertpvp.config;

import com.google.gson.JsonObject;
import java.io.IOException;

public final class ConfigMigrator {
    private ConfigMigrator() { }

    public static int version(JsonObject root) throws IOException {
        try {
            int version = root.has("schemaVersion") ? root.get("schemaVersion").getAsInt() : 0;
            if (version < 0 || version > ClientConfig.SCHEMA) throw new IOException("Unsupported schema: " + version);
            return version;
        } catch (RuntimeException ex) { throw new IOException("Invalid schema", ex); }
    }

    public static JsonObject migrate(JsonObject root) throws IOException {
        version(root);
        // 0: unversioned layout. 1 -> 2: Glass 2.0 adds defaults, retaining user positions.
        root.addProperty("schemaVersion", ClientConfig.SCHEMA);
        return root;
    }
}
