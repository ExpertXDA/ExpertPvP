package dev.expertpvp.config;

import java.io.IOException;
import java.nio.file.*;
import java.util.List;

public final class ProfileManager {
    private final ConfigManager configs;
    private final Path profiles;

    public ProfileManager(ConfigManager configs) throws IOException {
        this.configs = configs; profiles = configs.directory().resolve("profiles");
        Files.createDirectories(profiles);
        String[] names = {"expert-glass", "minimal", "classic"};
        for (int i = 0; i < names.length; i++) {
            Path path = path(names[i]);
            if (!Files.exists(path)) ConfigManager.write(path, ClientConfig.preset(ClientConfig.Theme.values()[i]));
        }
    }

    private Path path(String name) throws IOException {
        if (name == null || !name.matches("[a-zA-Z0-9_-]{1,48}")) throw new IOException("Profile name: A-Z, 0-9, _ or -, max 48");
        Path p = profiles.resolve(name + ".json");
        if (Files.isSymbolicLink(p)) throw new IOException("Symbolic profiles are not supported");
        return p;
    }

    public List<String> list() throws IOException {
        try (var files = Files.list(profiles)) {
            return files.filter(p -> p.getFileName().toString().matches("[a-zA-Z0-9_-]{1,48}\\.json"))
                .map(p -> p.getFileName().toString().replaceFirst("\\.json$", "")).sorted().toList();
        }
    }

    public ClientConfig load(String name) throws IOException { return ConfigManager.read(path(name)); }
    public void save(String name, ClientConfig config) throws IOException {
        Path p = path(name);
        if (Files.exists(p)) configs.backup(p, "profile-overwrite");
        ConfigManager.write(p, config);
    }
    public Path export(String name, ClientConfig config) throws IOException {
        path(name);
        Path output = configs.directory().resolve("exports").resolve(name + ".json");
        ConfigManager.write(output, config); return output;
    }
    public ClientConfig importFile(Path file) throws IOException { return ConfigManager.read(file); }
}
