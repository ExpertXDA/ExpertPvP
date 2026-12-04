package dev.expertpvp.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

public final class ConfigManager implements AutoCloseable {
    public static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    public static final long MAX_BYTES = 1_048_576;
    private final Path directory;
    private final Consumer<String> errors;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ExpertPvP config writer"); t.setDaemon(true); return t;
    });
    private ClientConfig current;
    private volatile String lastError = "";

    public ConfigManager(Path directory, Consumer<String> errors) {
        this.directory = directory; this.errors = errors;
        current = load();
    }

    public Path directory() { return directory; }
    public ClientConfig get() { return current; }
    public String lastError() { return lastError; }
    public static ClientConfig copy(ClientConfig config) { return JSON.fromJson(JSON.toJson(config), ClientConfig.class); }

    private ClientConfig load() {
        Path path = directory.resolve("config.json");
        try {
            Files.createDirectories(directory);
            if (!Files.exists(path)) {
                ClientConfig initial = new ClientConfig(); write(path, initial); return initial;
            }
            JsonObject root = readObject(path);
            int version = ConfigMigrator.version(root);
            if (version < ClientConfig.SCHEMA) backup(path, "migration");
            ClientConfig loaded = JSON.fromJson(ConfigMigrator.migrate(root), ClientConfig.class);
            if (loaded == null) throw new IOException("Empty configuration");
            loaded.validate();
            if (version < ClientConfig.SCHEMA) write(path, loaded);
            return loaded;
        } catch (Exception ex) {
            fail("Configuration recovery: " + ex.getMessage());
            try {
                if (Files.exists(path)) backup(path, "recovery");
                // Preserve unsupported future formats in place; do not destroy user data.
                if (!String.valueOf(ex.getMessage()).startsWith("Unsupported schema")) write(path, new ClientConfig());
            } catch (IOException backupError) { fail(backupError.toString()); }
            return new ClientConfig();
        }
    }

    public void apply(ClientConfig next) {
        next.validate(); current = copy(next); save();
    }

    public void save() {
        String snapshot = JSON.toJson(current);
        writer.submit(() -> {
            try {
                Path file = directory.resolve("config.json");
                if (Files.exists(file) && ConfigMigrator.version(readObject(file)) > ClientConfig.SCHEMA) return;
                atomicWrite(file, snapshot);
            } catch (Exception ex) { fail("Could not save configuration: " + ex.getMessage()); }
        });
    }

    private void fail(String message) { lastError = message; errors.accept(message); }

    public static JsonObject readObject(Path path) throws IOException {
        if (Files.size(path) > MAX_BYTES) throw new IOException("JSON exceeds 1 MiB");
        try {
            var root = JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8));
            if (!root.isJsonObject()) throw new IOException("Expected a JSON object");
            return root.getAsJsonObject();
        } catch (RuntimeException ex) { throw new IOException("Malformed JSON: " + path.getFileName(), ex); }
    }

    public void backup(Path file, String reason) throws IOException {
        Path backups = directory.resolve("backups"); Files.createDirectories(backups);
        Path target = backups.resolve(file.getFileName() + "." + reason + "." + java.util.UUID.randomUUID() + ".json");
        Files.copy(file, target);
    }

    public static ClientConfig read(Path path) throws IOException {
        try {
            JsonObject root = readObject(path); ConfigMigrator.version(root);
            ClientConfig c = JSON.fromJson(ConfigMigrator.migrate(root), ClientConfig.class);
            c.validate(); return c;
        } catch (RuntimeException ex) { throw new IOException("Invalid profile values", ex); }
    }

    public static void write(Path path, ClientConfig config) throws IOException { atomicWrite(path, JSON.toJson(config)); }

    public static void atomicWrite(Path path, String json) throws IOException {
        Files.createDirectories(path.toAbsolutePath().getParent());
        Path tmp = Files.createTempFile(path.toAbsolutePath().getParent(), ".expertpvp-", ".tmp");
        try {
            Files.writeString(tmp, json, StandardCharsets.UTF_8);
            try { Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException ex) { Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(tmp); }
    }

    @Override public void close() {
        writer.shutdown();
        try { if (!writer.awaitTermination(3, TimeUnit.SECONDS)) writer.shutdownNow(); }
        catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
    }
}
