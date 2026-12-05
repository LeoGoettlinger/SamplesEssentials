package su.samplecraft.essentials.config;

import org.bukkit.configuration.file.YamlConfiguration;
import su.samplecraft.essentials.SamplesEssentials;

import java.io.File;
import java.io.IOException;

/**
 * Small helper for per-module YAML data files (player storages, caches, ...).
 * Data lives in {@code <categoria>/<module>/data/<name>.yml}.
 */
public final class ModuleStorage {

    private final SamplesEssentials plugin;
    private final File file;
    private YamlConfiguration cfg;

    public ModuleStorage(SamplesEssentials plugin, File folder, String fileName) {
        this.plugin = plugin;
        this.file = new File(folder, fileName);
        this.cfg = YamlConfiguration.loadConfiguration(file);
    }

    public YamlConfiguration yaml() {
        return cfg;
    }

    public File file() {
        return file;
    }

    public void save() {
        write(serialise());
    }

    /**
     * Serialises now and writes the result on the async watchdog thread.
     * The YAML tree is a plain HashMap, so iterating it while the main thread
     * calls {@code set()} throws ConcurrentModificationException - the snapshot
     * has to happen here, on the calling (main) thread, and only the disk write
     * may be async.
     */
    public void saveLater() {
        String snapshot = serialise();
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> write(snapshot));
    }

    private String serialise() {
        return cfg.saveToString();
    }

    private void write(String contents) {
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.isDirectory()) {
                parent.mkdirs();
            }
            try (java.io.Writer writer = new java.io.OutputStreamWriter(
                    new java.io.FileOutputStream(file), java.nio.charset.StandardCharsets.UTF_8)) {
                writer.write(contents);
            }
        } catch (IOException e) {
            plugin.getLogger().warning("Could not save " + file.getName() + ": " + e.getMessage());
        }
    }

    public void reload() {
        this.cfg = YamlConfiguration.loadConfiguration(file);
    }
}
