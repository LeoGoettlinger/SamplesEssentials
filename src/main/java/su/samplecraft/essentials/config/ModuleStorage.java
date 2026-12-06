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
    private final java.util.concurrent.locks.ReentrantLock writeLock =
            new java.util.concurrent.locks.ReentrantLock();
    /** Bumped for every snapshot; a late task must not overwrite a newer one. */
    private final java.util.concurrent.atomic.AtomicLong snapshotSeq =
            new java.util.concurrent.atomic.AtomicLong();
    private long lastWrittenSeq;
    private final Object flushLock = new Object();
    private boolean flushQueued;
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
        // A synchronous write makes any queued flush redundant; drop the flag so a
        // cancelled task cannot leave the storage thinking a flush is still pending.
        synchronized (flushLock) {
            flushQueued = false;
        }
        write(snapshotSeq.incrementAndGet(), serialise());
    }

    /**
     * Serialises now and writes the result on the async watchdog thread.
     * The YAML tree is a plain HashMap, so iterating it while the main thread
     * calls {@code set()} throws ConcurrentModificationException - the snapshot
     * has to happen here, on the calling (main) thread, and only the disk write
     * may be async.
     */
    public void saveLater() {
        // Coalesce: a burst of set()+saveLater() calls (auction listings, order
        // updates) used to serialise the whole YAML tree once per call on the main
        // thread. Instead one task is queued; every later call in the same tick
        // joins it, and the tree is serialised once when it runs.
        synchronized (flushLock) {
            if (flushQueued) {
                return;
            }
            flushQueued = true;
        }
        try {
            plugin.getServer().getScheduler().runTask(plugin, this::flushPending);
        } catch (IllegalStateException schedulerGone) {
            // Server shutdown disables the scheduler before plugins are disabled, so
            // every saveLater() during onDisable would otherwise be dropped silently.
            // Writing inline is slower but keeps the data.
            flushPending();
        }
    }

    /**
     * Serialises the current tree (on the calling thread) and hands the text to the
     * async writer. Safe to call from anywhere; serialising twice is avoided by the
     * queued flag but never wrong, since the sequence check drops stale snapshots.
     */
    private void flushPending() {
        synchronized (flushLock) {
            if (!flushQueued) {
                return;
            }
            flushQueued = false;
        }
        long seq = snapshotSeq.incrementAndGet();
        String snapshot = serialise();
        try {
            plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> write(seq, snapshot));
        } catch (IllegalStateException schedulerGone) {
            write(seq, snapshot);
        }
    }

    private String serialise() {
        return cfg.saveToString();
    }

    private void write(long seq, String contents) {
        // Async saves can reach the disk out of order. The lock serialises the
        // writes; the sequence check drops a stale snapshot that lost the race.
        writeLock.lock();
        try {
            if (seq <= lastWrittenSeq) {
                return;
            }
            lastWrittenSeq = seq;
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
        } finally {
            writeLock.unlock();
        }
    }

    public void reload() {
        this.cfg = YamlConfiguration.loadConfiguration(file);
    }
}
