package su.samplecraft.essentials.modules.world;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionDefault;
import org.jetbrains.annotations.NotNull;
import su.samplecraft.essentials.SamplesEssentials;
import su.samplecraft.essentials.module.EssentialsModule;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Named teleport targets, taken from the warp half of EssentialsX
 * ({@code EssentialsX-2.21.1.jar}). EssentialsX itself stays standalone because it
 * bundles much more (kits, jails, worth lists, item databases, per-user data), but
 * the server only used it for {@code /spawn} and {@code /warp <name>}, so that part
 * lives here and reads the old {@code warps/*.yml} files on first start.
 * <p>
 * Storage is {@code warps.yml}, one section per warp with {@code name}, {@code world},
 * {@code x}, {@code y}, {@code z}, {@code yaw} and {@code pitch}.
 * <p>
 * Commands: {@code /warp [name] [player]}, {@code /warps}, {@code /setwarp <name>},
 * {@code /delwarp <name>} and {@code /spawn [player]} (a shortcut for the warp
 * called {@code spawn}).
 */
public final class WarpsModule extends EssentialsModule {

    /** Pending warmup teleports, keyed by player. */
    private final Map<UUID, Long> pendingUntil = new ConcurrentHashMap<>();
    private final Map<UUID, String> pendingWarp = new ConcurrentHashMap<>();

    public WarpsModule(SamplesEssentials plugin) {
        super("world", "warps", "EssentialsX-2.21.1.jar",
                "Named teleport targets with /spawn, /warp, /setwarp and /delwarp");
    }

    @Override
    protected void onEnable() {
        ensurePermission("samplese.warps", "Use /warp and /spawn", PermissionDefault.TRUE);
        ensurePermission("samplese.warps.set", "Create and delete warps", PermissionDefault.OP);
        ensurePermission("samplese.warps.others", "Teleport other players", PermissionDefault.OP);
        ensureDefaultFile("config.yml");
        reloadConfig();
        importLegacyWarps();
        // always leave a usable file behind, even without any legacy import
        if (!warpFile().isFile()) {
            saveWarps(new YamlConfiguration());
        }
        command("warp", new WarpCommand());
        command("warps", new WarpCommand());
        command("setwarp", new SetWarpCommand());
        command("delwarp", new DelWarpCommand());
        command("spawn", new SpawnCommand());
        onDisableHook(this::unbindCommands);
        onDisableHook(() -> {
            pendingUntil.clear();
            pendingWarp.clear();
        });
        syncRepeat(20L, 20L, this::tick);
    }

    /* ------------------------------------------------------------------ */
    /* storage                                                            */
    /* ------------------------------------------------------------------ */

    private File warpFile() {
        return new File(getModuleFolder(), "warps.yml");
    }

    private YamlConfiguration loadWarps() {
        return YamlConfiguration.loadConfiguration(warpFile());
    }

    private void saveWarps(YamlConfiguration yaml) {
        try {
            File folder = getModuleFolder();
            if (!folder.isDirectory()) {
                folder.mkdirs();
            }
            yaml.save(warpFile());
        } catch (Exception e) {
            plugin.getLogger().warning("Could not save warps: " + e.getMessage());
        }
    }

    /**
     * Copies the old {@code warps/*.yml} files on the very first start. Skipped once
     * {@code warps.yml} exists, so later edits are never overwritten.
     */
    private void importLegacyWarps() {
        if (warpFile().isFile()) {
            return;
        }
        File legacyFolder = new File(plugin.getDataFolder().getParentFile(), "Essentials/warps");
        if (!legacyFolder.isDirectory()) {
            return;
        }
        File[] files = legacyFolder.listFiles((dir, name) -> name.endsWith(".yml"));
        if (files == null || files.length == 0) {
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        int count = 0;
        for (File source : files) {
            YamlConfiguration legacy = YamlConfiguration.loadConfiguration(source);
            String world = legacy.getString("world-name", legacy.getString("world"));
            String name = legacy.getString("name");
            if (world == null || name == null) {
                continue;
            }
            double x = legacy.getDouble("x");
            double y = legacy.getDouble("y");
            double z = legacy.getDouble("z");
            double yaw = legacy.getDouble("yaw");
            double pitch = legacy.getDouble("pitch");
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                    || !Double.isFinite(yaw) || !Double.isFinite(pitch)) {
                plugin.getLogger().warning("Warps: skipping legacy warp '" + name
                        + "' with non-finite coordinates");
                continue;
            }
            String id = source.getName().replace(".yml", "").toLowerCase(Locale.ROOT);
            String base = "warps." + id + ".";
            yaml.set(base + "name", name);
            yaml.set(base + "world", world);
            yaml.set(base + "x", x);
            yaml.set(base + "y", y);
            yaml.set(base + "z", z);
            yaml.set(base + "yaw", yaw);
            yaml.set(base + "pitch", pitch);
            count++;
        }
        if (count > 0) {
            saveWarps(yaml);
            plugin.getLogger().info("Imported " + count + " warps from Essentials");
        }
    }

    private Set<String> warpIds() {
        ConfigurationSection root = loadWarps().getConfigurationSection("warps");
        return root == null ? new LinkedHashSet<>() : new LinkedHashSet<>(root.getKeys(false));
    }

    private Location warpLocation(String id) {
        YamlConfiguration yaml = loadWarps();
        String base = "warps." + id.toLowerCase(Locale.ROOT) + ".";
        String worldName = yaml.getString(base + "world");
        if (worldName == null) {
            return null;
        }
        World world = plugin.getServer().getWorld(worldName);
        if (world == null) {
            return null;
        }
        double x = yaml.getDouble(base + "x");
        double y = yaml.getDouble(base + "y");
        double z = yaml.getDouble(base + "z");
        double yaw = yaml.getDouble(base + "yaw");
        double pitch = yaml.getDouble(base + "pitch");
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || !Double.isFinite(yaw) || !Double.isFinite(pitch)) {
            // Do not turn a corrupt warp into a teleport to the world origin.
            return null;
        }
        return new Location(world, x, y, z, (float) yaw, (float) pitch);
    }

    /* ------------------------------------------------------------------ */
    /* teleporting                                                        */
    /* ------------------------------------------------------------------ */

    private void tick() {
        if (pendingUntil.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        for (Map.Entry<UUID, Long> entry : new ArrayList<>(pendingUntil.entrySet())) {
            if (entry.getValue() > now) {
                continue;
            }
            pendingUntil.remove(entry.getKey());
            String id = pendingWarp.remove(entry.getKey());
            Player player = plugin.getServer().getPlayer(entry.getKey());
            if (player == null || id == null || !player.isOnline()) {
                continue;
            }
            Location location = warpLocation(id);
            if (location == null) {
                send(player, "warp-missing-world", "warp", id);
                continue;
            }
            player.teleportAsync(safeTeleportTarget(location));
            send(player, "teleported", "warp", id);
        }
    }

    private void teleportTo(CommandSender sender, Player target, String id) {
        String lowered = id.toLowerCase(Locale.ROOT);
        Location location = warpLocation(lowered);
        if (location == null) {
            send(sender, "warp-unknown", "warp", id);
            return;
        }
        int warmup = Math.max(0, cfgInt("warmup-seconds", 0));
        if (warmup <= 0 || target != sender) {
            target.teleportAsync(safeTeleportTarget(location));
            send(sender, "teleported", "warp", lowered);
            return;
        }
        pendingUntil.put(target.getUniqueId(), System.currentTimeMillis() + warmup * 1000L);
        pendingWarp.put(target.getUniqueId(), lowered);
        send(sender, "warmup", "seconds", String.valueOf(warmup), "warp", lowered);
    }

    private Player target(CommandSender sender, String[] args, int index) {
        if (args.length > index && sender.hasPermission("samplese.warps.others")) {
            return plugin.getServer().getPlayerExact(args[index]);
        }
        return sender instanceof Player player ? player : null;
    }

    private void deny(CommandSender sender) {
        sender.sendMessage(plugin.getLang().component("no-permission",
                "permission", "samplese.warps"));
    }

    private static List<String> startsWith(Iterable<String> values, String prefix) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String value : values) {
            if (value.toLowerCase(Locale.ROOT).startsWith(lower)) {
                out.add(value);
            }
        }
        return out;
    }

    private List<String> onlineNames(String prefix) {
        List<String> names = new ArrayList<>();
        plugin.getServer().getOnlinePlayers().forEach(player -> names.add(player.getName()));
        return startsWith(names, prefix);
    }

    /* ------------------------------------------------------------------ */
    /* commands                                                           */
    /* ------------------------------------------------------------------ */

    private final class SpawnCommand implements CommandExecutor, TabCompleter {
        @Override
        public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command,
                                 @NotNull String label, String @NotNull [] args) {
            if (!sender.hasPermission("samplese.warps")) {
                deny(sender);
                return true;
            }
            Player target = target(sender, args, 0);
            if (target == null) {
                send(sender, "player-only");
                return true;
            }
            teleportTo(sender, target, "spawn");
            return true;
        }

        @Override
        public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command,
                                          @NotNull String alias, String @NotNull [] args) {
            if (args.length != 1 || !sender.hasPermission("samplese.warps.others")) {
                return List.of();
            }
            return onlineNames(args[0]);
        }
    }

    private final class WarpCommand implements CommandExecutor, TabCompleter {
        @Override
        public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command,
                                 @NotNull String label, String @NotNull [] args) {
            if (!sender.hasPermission("samplese.warps")) {
                deny(sender);
                return true;
            }
            if (args.length == 0) {
                send(sender, "warp-list", "warps", String.join(", ", warpIds()));
                return true;
            }
            Player target = target(sender, args, 1);
            if (target == null) {
                send(sender, "player-only");
                return true;
            }
            teleportTo(sender, target, args[0]);
            return true;
        }

        @Override
        public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command,
                                          @NotNull String alias, String @NotNull [] args) {
            if (args.length == 1) {
                return startsWith(warpIds(), args[0]);
            }
            if (args.length == 2 && sender.hasPermission("samplese.warps.others")) {
                return onlineNames(args[1]);
            }
            return List.of();
        }
    }

    private final class SetWarpCommand implements CommandExecutor, TabCompleter {
        @Override
        public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command,
                                 @NotNull String label, String @NotNull [] args) {
            if (!sender.hasPermission("samplese.warps.set")) {
                deny(sender);
                return true;
            }
            if (!(sender instanceof Player player)) {
                send(sender, "player-only");
                return true;
            }
            if (args.length != 1) {
                send(sender, "usage-setwarp");
                return true;
            }
            String id = args[0].toLowerCase(Locale.ROOT);
            Location location = player.getLocation();
            YamlConfiguration yaml = loadWarps();
            String base = "warps." + id + ".";
            yaml.set(base + "name", args[0]);
            yaml.set(base + "world", location.getWorld().getName());
            yaml.set(base + "x", location.getX());
            yaml.set(base + "y", location.getY());
            yaml.set(base + "z", location.getZ());
            yaml.set(base + "yaw", (double) location.getYaw());
            yaml.set(base + "pitch", (double) location.getPitch());
            saveWarps(yaml);
            send(sender, "warp-set", "warp", id);
            return true;
        }

        @Override
        public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command,
                                          @NotNull String alias, String @NotNull [] args) {
            return List.of();
        }
    }

    private final class DelWarpCommand implements CommandExecutor, TabCompleter {
        @Override
        public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command,
                                 @NotNull String label, String @NotNull [] args) {
            if (!sender.hasPermission("samplese.warps.set")) {
                deny(sender);
                return true;
            }
            if (args.length != 1) {
                send(sender, "usage-delwarp");
                return true;
            }
            String id = args[0].toLowerCase(Locale.ROOT);
            YamlConfiguration yaml = loadWarps();
            if (yaml.getConfigurationSection("warps." + id) == null) {
                send(sender, "warp-unknown", "warp", id);
                return true;
            }
            yaml.set("warps." + id, null);
            saveWarps(yaml);
            send(sender, "warp-deleted", "warp", id);
            return true;
        }

        @Override
        public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command,
                                          @NotNull String alias, String @NotNull [] args) {
            if (args.length == 1) {
                return startsWith(warpIds(), args[0]);
            }
            return List.of();
        }
    }
}
