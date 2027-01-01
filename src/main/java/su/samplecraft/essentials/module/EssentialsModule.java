package su.samplecraft.essentials.module;

import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.Listener;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.scheduler.BukkitTask;
import su.samplecraft.essentials.SamplesEssentials;
import su.samplecraft.essentials.util.Text;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Base class of every module.
 * <p>
 * Each legacy plugin from the old server became exactly one module. Modules are
 * grouped by categoria and each one owns a folder:
 * <pre>
 * plugins/SamplesEssentials/&lt;categoria&gt;/&lt;module&gt;/config.yml
 * plugins/SamplesEssentials/&lt;categoria&gt;/&lt;module&gt;/data/...
 * </pre>
 * A module is only enabled when the toggle in the main config is {@code true}.
 */
public abstract class EssentialsModule {

    private final String categoria;
    private final String name;
    private final String legacySource;
    private final String description;
    protected final SamplesEssentials plugin;

    private final List<Runnable> disableHooks = new ArrayList<>();
    private final List<Listener> listeners = new ArrayList<>();
    /**
     * Task handles, cancelled on disable. Copy-on-write because a running task may
     * schedule the next one (a repeat callback calling syncLater) while disable() is
     * iterating the same list - a plain ArrayList throws there.
     */
    private final List<BukkitTask> tasks = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final List<PluginCommand> executors = new ArrayList<>();
    private YamlConfiguration config;
    private boolean enabled;
    /** Plain-text titles of menus this module opens, so disable() can close them. */
    private final java.util.Set<String> ownedViewTitles = new java.util.HashSet<>();
    /** Non-finite config values are reported once per key until the next reload. */
    private final Set<String> nonFiniteConfigWarnings = ConcurrentHashMap.newKeySet();

    protected EssentialsModule(String categoria, String name, String legacySource, String description) {
        this.categoria = categoria;
        this.name = name;
        this.legacySource = legacySource;
        this.description = description;
        this.plugin = SamplesEssentials.getInstance();
    }

    /* ------------------------------------------------------------------ */
    /* metadata                                                           */
    /* ------------------------------------------------------------------ */

    public String getCategoria() {
        return categoria;
    }

    public String getName() {
        return name;
    }

    public String getKey() {
        return categoria + "/" + name;
    }

    /** Original jar this module was merged from - shown by {@code /samplese modules}. */
    public String getLegacySource() {
        return legacySource;
    }

    public String getDescription() {
        return description;
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** plugins/SamplesEssentials/<categoria>/<module>/ */
    public File getModuleFolder() {
        File folder = new File(new File(plugin.getDataFolder(), categoria), name);
        if (!folder.isDirectory() && !folder.mkdirs()) {
            plugin.getLogger().warning("Could not create module folder " + folder);
        }
        return folder;
    }

    public File getDataFolder() {
        File folder = new File(getModuleFolder(), "data");
        if (!folder.isDirectory() && !folder.mkdirs()) {
            plugin.getLogger().warning("Could not create data folder " + folder);
        }
        return folder;
    }

    public File getConfigFile() {
        return new File(getModuleFolder(), "config.yml");
    }

    /* ------------------------------------------------------------------ */
    /* lifecycle                                                          */
    /* ------------------------------------------------------------------ */

    public final void enable() {
        if (enabled) {
            return;
        }
        enabled = true;
        try {
            this.config = loadConfig();
            onEnable();
        } catch (Throwable t) {
            plugin.getLogger().severe("Module '" + getKey() + "' failed to enable: " + t);
            t.printStackTrace();
            // never leave a half-initialised module behind
            try {
                disable();
            } catch (Throwable ignored) {
                // already failing
            }
        }
    }

    public final void disable() {
        if (!enabled) {
            return;
        }
        for (BukkitTask task : tasks) {
            try {
                task.cancel();
            } catch (Exception ignored) {
                // scheduler already shut down
            }
        }
        tasks.clear();
        // Players still staring at one of this module's menus would keep an interactive
        // view whose handler is gone the moment the listeners below unregister - the
        // inventory stays open, clicks do nothing, and any items sitting in a real
        // container are stranded. Close the views first, while the module is intact.
        closeOpenViews();
        // A disabled module must stop reacting to events too, not just stop its tasks.
        for (Listener listener : listeners) {
            try {
                org.bukkit.event.HandlerList.unregisterAll(listener);
            } catch (Exception ignored) {
                // plugin already disabled
            }
        }
        listeners.clear();
        for (Runnable hook : disableHooks) {
            try {
                hook.run();
            } catch (Exception ignored) {
                // best effort
            }
        }
        disableHooks.clear();
        try {
            onDisable();
        } catch (Throwable t) {
            plugin.getLogger().warning("Module '" + getKey() + "' errored while disabling: " + t);
        }
        enabled = false;
    }

    /**
     * Closes every player's inventory view that belongs to a module inventory.
     * Modules with menus register their titles through {@link #ownView(String)}; anything
     * else is left alone so a module can never close an unrelated container.
     */
    private void closeOpenViews() {
        if (ownedViewTitles.isEmpty()) {
            return;
        }
        for (org.bukkit.entity.Player player : plugin.getServer().getOnlinePlayers()) {
            org.bukkit.inventory.InventoryView view = player.getOpenInventory();
            if (view == null) {
                continue;
            }
            String title = plainTitle(view);
            if (title != null) {
                String stripped = title.strip();
                // Prefix match: menu titles carry dynamic parts (home names, player
                // names), so the registered text is the fixed head of the title.
                for (String owned : ownedViewTitles) {
                    if (stripped.startsWith(owned)) {
                        try {
                            // Fires this module's own InventoryCloseEvent handler, which
                            // hands stored items back - so any failure here must not
                            // abort the rest of disable().
                            player.closeInventory();
                        } catch (Throwable t) {
                            plugin.getLogger().warning("Could not close view for "
                                    + player.getName() + ": " + t);
                        }
                        break;
                    }
                }
            }
        }
        ownedViewTitles.clear();
    }

    private static String plainTitle(org.bukkit.inventory.InventoryView view) {
        try {
            return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
                    .plainText().serialize(view.title());
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Plain text of a menu title as it will appear on screen, computed from the raw
     * config text the module passed to {@code Text.parse}. Colours are stripped so the
     * result can be compared against {@code InventoryView#title()}.
     */
    protected static String plainTitleOf(String rawTitle) {
        if (rawTitle == null) {
            return null;
        }
        try {
            return su.samplecraft.essentials.util.Text.plain(su.samplecraft.essentials.util.Text.parse(rawTitle));
        } catch (Throwable ignored) {
            return rawTitle;
        }
    }

    /** Registers a menu title as belonging to this module; see {@link #closeOpenViews()}. */
    protected final void ownView(String plainTitle) {
        if (plainTitle == null || plainTitle.isBlank()) {
            return;
        }
        String title = plainTitle.strip();
        // Titles often end in a dynamic part (a player or home name). Only the fixed
        // head is registered, so every variant of that menu prefix-matches it.
        int cut = title.length();
        for (String marker : new String[]{" of ", ": "}) {
            int at = title.lastIndexOf(marker);
            if (at > 0 && at < cut) {
                cut = at + marker.length();
            }
        }
        String fixed = title.substring(0, cut).strip();
        ownedViewTitles.add(fixed.isEmpty() ? title : fixed);
    }

    /**
     * Nudges a stored teleport target onto solid, breathable ground.
     *
     * <p>Homes, warps and grave positions are saved coordinates. The world moves on
     * around them: a block gets placed into the spot, lava flows in, a chunk is
     * regenerated. Teleporting there verbatim buries the player in a wall or drops them
     * into lava - and dying costs them their inventory.
     *
     * <p>Unlike the random-teleport search this never rejects a target: it looks for the
     * nearest standing position (up first, then down) and, if the column is hopeless,
     * falls back to the surface at those coordinates. A home is still reachable.
     *
     * @return a safe location in the same world, or the argument itself when the world
     *         is missing and nothing can be resolved.
     */
    protected static org.bukkit.Location safeTeleportTarget(org.bukkit.Location target) {
        if (target == null) {
            return null;
        }
        org.bukkit.World world = target.getWorld();
        if (world == null) {
            return target;
        }
        int x = target.getBlockX();
        int y = target.getBlockY();
        int z = target.getBlockZ();
        int minY = world.getMinHeight() + 1;
        int maxY = world.getMaxHeight() - 2;

        // The exact spot, then a few blocks up (the floor was built over), then down
        // (the floor was removed).
        for (int dy = 0; dy <= 4; dy++) {
            org.bukkit.Location candidate = standingAt(world, x, y + dy, z, target);
            if (candidate != null) {
                return candidate;
            }
        }
        for (int dy = 1; dy <= 8; dy++) {
            if (y - dy < minY) {
                break;
            }
            org.bukkit.Location candidate = standingAt(world, x, y - dy, z, target);
            if (candidate != null) {
                return candidate;
            }
        }

        // Column is unusable (solid rock, deep lava, void): use the surface instead.
        int surface = world.getHighestBlockYAt(x, z);
        if (surface > minY && surface < maxY) {
            org.bukkit.Location candidate = standingAt(world, x, surface, z, target);
            if (candidate != null) {
                return candidate;
            }
        }
        // Nothing better available: at least keep the look direction and the world.
        org.bukkit.Location fallback = target.clone();
        fallback.setY(Math.max(minY, Math.min(maxY, y)));
        return fallback;
    }

    /**
     * A standing position at exactly (x, y, z): solid floor below, two free blocks at
     * feet and head, and nothing immediately lethal there.
     */
    private static org.bukkit.Location standingAt(org.bukkit.World world, int x, int y, int z,
                                                   org.bukkit.Location look) {
        if (y <= world.getMinHeight() || y >= world.getMaxHeight() - 1) {
            return null;
        }
        org.bukkit.block.Block feet = world.getBlockAt(x, y, z);
        org.bukkit.block.Block head = world.getBlockAt(x, y + 1, z);
        org.bukkit.block.Block floor = world.getBlockAt(x, y - 1, z);
        if (!isPassable(feet) || !isPassable(head)) {
            return null;
        }
        if (!floor.getType().isSolid() || isLethal(floor.getType())) {
            return null;
        }
        if (isLethal(feet.getType()) || isLethal(head.getType())) {
            return null;
        }
        return new org.bukkit.Location(world, x + 0.5, y, z + 0.5, look.getYaw(), look.getPitch());
    }

    /** Blocks a player can stand inside without suffocating. */
    private static boolean isPassable(org.bukkit.block.Block block) {
        org.bukkit.Material type = block.getType();
        if (type.isAir()) {
            return true;
        }
        // Sign posts, grass, snow layers and the like are walked through.
        return !type.isSolid() && type != org.bukkit.Material.LAVA && type != org.bukkit.Material.WATER
                && type != org.bukkit.Material.FIRE && type != org.bukkit.Material.SOUL_FIRE
                && type != org.bukkit.Material.POWDER_SNOW && type != org.bukkit.Material.CACTUS
                && type != org.bukkit.Material.MAGMA_BLOCK && type != org.bukkit.Material.SWEET_BERRY_BUSH;
    }

    /** Blocks that hurt or kill on contact. */
    private static boolean isLethal(org.bukkit.Material type) {
        return switch (type) {
            case LAVA, FIRE, SOUL_FIRE, MAGMA_BLOCK, CACTUS, SWEET_BERRY_BUSH, POWDER_SNOW,
                 CAMPFIRE, SOUL_CAMPFIRE, WITHER_ROSE -> true;
            default -> false;
        };
    }

    protected abstract void onEnable();

    protected void onDisable() {
        // optional
    }

    /* ------------------------------------------------------------------ */
    /* config                                                             */
    /* ------------------------------------------------------------------ */

    private YamlConfiguration loadConfig() {
        File file = getConfigFile();
        if (!file.isFile()) {
            // extract the packaged default: defaults/<categoria>/<module>/config.yml
            String resource = "defaults/" + categoria + "/" + name + "/config.yml";
            try (InputStream in = plugin.getResource(resource)) {
                if (in != null) {
                    File parent = file.getParentFile();
                    if (parent != null && !parent.isDirectory()) {
                        parent.mkdirs();
                    }
                    Files.copy(in, file.toPath());
                }
            } catch (Exception e) {
                plugin.getLogger().warning("Could not extract default config for " + getKey() + ": " + e.getMessage());
            }
        }
        return YamlConfiguration.loadConfiguration(file);
    }

    /**
     * Copies {@code defaults/<categoria>/<module>/<fileName>} into the module folder
     * when it does not exist yet and returns the file (e.g. tags.yml, messages.yml).
     */
    protected File ensureDefaultFile(String fileName) {
        File file = new File(getModuleFolder(), fileName);
        if (file.isFile()) {
            return file;
        }
        String resource = "defaults/" + categoria + "/" + name + "/" + fileName;
        try (InputStream in = plugin.getResource(resource)) {
            if (in == null) {
                return file;
            }
            File parent = file.getParentFile();
            if (parent != null && !parent.isDirectory()) {
                parent.mkdirs();
            }
            Files.copy(in, file.toPath());
        } catch (Exception e) {
            plugin.getLogger().warning("Could not extract default " + resource + ": " + e.getMessage());
        }
        return file;
    }

    /** Per-module config.yml, reloaded by /samplese reload. */
    protected YamlConfiguration config() {
        return config;
    }

    protected void reloadConfig() {
        this.config = YamlConfiguration.loadConfiguration(getConfigFile());
        nonFiniteConfigWarnings.clear();
    }

    /**
     * Turns user input into something safe to use as a file name. Players type
     * area/zone/build names, and a raw {@code ../../other} in {@code new File(folder, name)}
     * escapes the module folder entirely.
     *
     * @return a sanitised name, or {@code null} when nothing usable is left
     */
    protected static String safeFileName(String raw) {
        if (raw == null) {
            return null;
        }
        String cleaned = raw.trim().toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[^a-z0-9_-]", "_")
                .replaceAll("^[_.]+", "");
        return cleaned.isEmpty() ? null : cleaned;
    }

    protected boolean cfgBool(String path, boolean def) {
        return config.getBoolean(path, def);
    }

    protected int cfgInt(String path, int def) {
        return config.getInt(path, def);
    }

    protected double cfgDouble(String path, double def) {
        double value = config.getDouble(path, def);
        if (Double.isFinite(value)) {
            return value;
        }
        if (nonFiniteConfigWarnings.add(getKey() + "/" + path)) {
            plugin.getLogger().warning("Module '" + getKey() + "': config '" + path
                    + "' is not finite (" + value + "), using default " + def);
        }
        return def;
    }

    /** Replaces NaN and infinities without rejecting zero or negative finite values. */
    protected static double finiteOrDefault(double value, double fallback) {
        return Double.isFinite(value) ? value : fallback;
    }

    protected String cfgString(String path, String def) {
        return config.getString(path, def);
    }

    protected List<String> cfgStringList(String path) {
        return config.getStringList(path);
    }

    protected void saveConfigValue(String path, Object value) {
        config.set(path, value);
        try {
            config.save(getConfigFile());
        } catch (Exception e) {
            plugin.getLogger().warning("Could not save " + getConfigFile() + ": " + e.getMessage());
        }
    }

    /* ------------------------------------------------------------------ */
    /* helpers for subclasses                                             */
    /* ------------------------------------------------------------------ */

    protected void listen(Listener listener) {
        // Registering the same listener twice makes every event fire twice for this
        // module - doubled rewards, doubled experience, doubled anything a handler
        // pays out. Cheaper to guard than to chase the symptom later.
        if (listener == null || listeners.contains(listener)) {
            return;
        }
        plugin.getServer().getPluginManager().registerEvents(listener, plugin);
        listeners.add(listener);
    }

    /** Registers a command declared in plugin.yml and binds it to the handler. */
    protected void command(String label, org.bukkit.command.CommandExecutor executor) {
        PluginCommand cmd = plugin.getCommand(label);
        if (cmd == null) {
            plugin.getLogger().warning("Command /" + label + " is missing from plugin.yml (module " + getKey() + ")");
            return;
        }
        cmd.setExecutor(executor);
        if (executor instanceof org.bukkit.command.TabCompleter completer) {
            cmd.setTabCompleter(completer);
        }
        executors.add(cmd);
    }

    /** Unbinds commands so a disabled module can no longer be executed. */
    protected void unbindCommands() {
        for (PluginCommand cmd : executors) {
            cmd.setExecutor(null);
            cmd.setTabCompleter(null);
        }
        executors.clear();
    }

    /**
     * Drops tasks that were cancelled or already finished.
     *
     * <p>Every scheduled callback lands in the tasks list so disable() can cancel it.
     * One-shot callbacks - a boss bar hiding itself 60 ticks later, a delayed reward -
     * are frequent, and without this the list keeps a reference to every task ever
     * scheduled for the life of the module.
     */
    private void pruneFinishedTasks() {
        tasks.removeIf(task -> {
            try {
                return task.isCancelled();
            } catch (Throwable ignored) {
                return false;
            }
        });
    }

    /**
     * Runs once on the next tick. Tracked like the repeating tasks: a reload disables
     * and re-enables in the same tick, and an untracked callback then fires against a
     * module that has been torn down and rebuilt in between (or has shut a menu the
     * callback now closes again).
     */
    protected BukkitTask sync(Runnable r) {
        pruneFinishedTasks();
        BukkitTask task = plugin.getServer().getScheduler().runTask(plugin, r);
        tasks.add(task);
        return task;
    }

    /** Runs once after a delay; cancelled if the module is disabled first. */
    protected BukkitTask syncLater(long ticks, Runnable r) {
        pruneFinishedTasks();
        BukkitTask task = plugin.getServer().getScheduler().runTaskLater(plugin, r, ticks);
        tasks.add(task);
        return task;
    }

    /**
     * Repeating task that is cancelled automatically when the module is disabled.
     * Every repeating task has to go through here (or cancel itself in an
     * onDisableHook) - a reload that disables the module must not leave it ticking.
     */
    protected BukkitTask syncRepeat(long delayTicks, long periodTicks, Runnable r) {
        pruneFinishedTasks();
        BukkitTask task = plugin.getServer().getScheduler()
                .runTaskTimer(plugin, r, delayTicks, periodTicks);
        tasks.add(task);
        return task;
    }

    /** Runs once off-thread; cancelled if the module is disabled first. */
    protected BukkitTask async(Runnable r) {
        pruneFinishedTasks();
        BukkitTask task = plugin.getServer().getScheduler().runTaskAsynchronously(plugin, r);
        tasks.add(task);
        return task;
    }

    /** Async twin of {@link #syncRepeat}, cancelled on disable as well. */
    protected BukkitTask asyncRepeat(long delayTicks, long periodTicks, Runnable r) {
        pruneFinishedTasks();
        BukkitTask task = plugin.getServer().getScheduler()
                .runTaskTimerAsynchronously(plugin, r, delayTicks, periodTicks);
        tasks.add(task);
        return task;
    }

    protected void onDisableHook(Runnable r) {
        disableHooks.add(r);
    }

    protected void ensurePermission(String node, String description, PermissionDefault def) {
        if (plugin.getServer().getPluginManager().getPermission(node) == null) {
            plugin.getServer().getPluginManager().addPermission(
                    new org.bukkit.permissions.Permission(node, description, def));
        }
    }

    /* ------------------------------------------------------------------ */
    /* messaging                                                          */
    /* ------------------------------------------------------------------ */

    /**
     * Resolves a key from this module's language file
     * ({@code lang/<locale>/<categoria>/<module>.yml}). Falls back to
     * {@code common.yml} and finally to the packaged English default.
     */
    protected String msg(String key, String... kv) {
        return plugin.getLang().get(categoria + "." + name + "." + key, kv);
    }

    protected net.kyori.adventure.text.Component msgComponent(String key, String... kv) {
        return Text.parse(msg(key, kv));
    }

    /** Generic message from {@code common.yml} (prefix, no-permission, ...). */
    protected String common(String key, String... kv) {
        return plugin.getLang().get(key, kv);
    }

    protected void send(org.bukkit.command.CommandSender to, String key, String... kv) {
        if (to != null) {
            to.sendMessage(msg(key, kv));
        }
    }

    /** Sends a common.yml message. */
    protected void sendCommon(org.bukkit.command.CommandSender to, String key, String... kv) {
        if (to != null) {
            to.sendMessage(common(key, kv));
        }
    }

    protected String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }
}
