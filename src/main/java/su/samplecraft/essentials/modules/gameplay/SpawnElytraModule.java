package su.samplecraft.essentials.modules.gameplay;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.util.Vector;
import su.samplecraft.essentials.module.EssentialsModule;

import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Merged from {@code spawnelytra-1.5.jar} (com.blaxk.spawnelytra.Main).
 * <p>
 * The original lets players glide inside a configured spawn area without a
 * real elytra, with a configurable boost (forward/upward) and a max boost
 * count per flight. This port keeps the world/area/boost structure from the
 * old config: per-world {@code spawn_area} (circular or rectangular),
 * {@code activation_mode} (double_jump / sneak_jump), boost strength,
 * direction and cooldown.
 */
public final class SpawnElytraModule extends EssentialsModule implements Listener {

    private final Map<UUID, Integer> boostsUsed = new ConcurrentHashMap<>();
    /**
     * Players whose allow-flight flag was set by this module. Without it we cannot tell
     * a grant of ours from one the game mode or another plugin owns, and revoking the
     * wrong one either hands out permanent survival flight or strips creative flight.
     */
    private final java.util.Set<UUID> grantedFlight = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Runtime config reads are frequent; report each invalid key only once per load. */
    private final Set<String> numericWarnings = ConcurrentHashMap.newKeySet();

    public SpawnElytraModule(su.samplecraft.essentials.SamplesEssentials plugin) {
        super("gameplay", "spawnelytra", "spawnelytra-1.5.jar", "Elytra gliding inside configured spawn areas with boosts");
    }

    @Override
    protected void onEnable() {
        numericWarnings.clear();
        ensurePermission("samplese.spawnelytra", "Manage the spawn elytra", org.bukkit.permissions.PermissionDefault.OP);
        command("spawnelytra", (sender, command, label, args) -> {
            if (!sender.hasPermission("samplese.spawnelytra")) {
                sender.sendMessage(plugin.getLang().component("no-permission"));
                return true;
            }
            if (!(sender instanceof Player player)) {
                sender.sendMessage(plugin.getLang().component("players-only"));
                return true;
            }
            if (args.length > 1 && args[0].equalsIgnoreCase("visualize")
                    && args[1].equalsIgnoreCase("stop")) {
                stopVisualization(player);
            } else if (args.length > 0 && args[0].equalsIgnoreCase("visualize")) {
                visualize(player);
            } else if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
                reloadConfig();
                player.sendMessage(plugin.getLang().component("reloaded"));
            } else {
                player.sendMessage(msgComponent("usage"));
            }
            return true;
        });
        onDisableHook(this::unbindCommands);
        onDisableHook(this::releaseAllGrants);
        listen(this);
    }

    @Override
    protected void reloadConfig() {
        super.reloadConfig();
        numericWarnings.clear();
    }

    private ConfigurationSection worldConfig(Player player) {
        String world = player.getWorld().getName();
        ConfigurationSection section = config().getConfigurationSection("worlds." + world);
        if (section == null) {
            section = config().getConfigurationSection("worlds.default");
        }
        return section != null && section.getBoolean("enabled", true) ? section : null;
    }

    /** Returns null for a non-finite value and logs each config key only once per load. */
    private Double finiteDouble(ConfigurationSection section, String path, double def) {
        double value = section.getDouble(path, def);
        if (Double.isFinite(value)) {
            return value;
        }
        String key = section.getCurrentPath() + "." + path;
        if (numericWarnings.add(key)) {
            plugin.getLogger().warning("SpawnElytra: '" + key + "' is not finite");
        }
        return null;
    }

    private boolean inArea(Player player, ConfigurationSection world) {
        ConfigurationSection area = world.getConfigurationSection("spawn_area");
        if (area == null) {
            return false;
        }
        Location location = player.getLocation();
        // "auto" means the world spawn decides; the shipped config also carries
        // explicit 0/64/0 coordinates, so the mode has to be honoured - asking for
        // the coordinates with a spawn fallback silently centres the area on 0/0.
        boolean autoCentre = "auto".equalsIgnoreCase(area.getString("mode", "auto"));
        Double x2 = finiteDouble(area, "x2", 0);
        Double y2 = finiteDouble(area, "y2", 0);
        Double z2 = finiteDouble(area, "z2", 0);
        if (x2 == null || y2 == null || z2 == null) {
            return false;
        }
        if ("circular".equalsIgnoreCase(area.getString("area_type", "circular"))
                && (autoCentre || (x2 == 0 && y2 == 0 && z2 == 0))) {
            Location spawn = player.getWorld().getSpawnLocation();
            Location center;
            if (autoCentre) {
                center = spawn;
            } else {
                Double x = finiteDouble(area, "x", spawn.getX());
                Double y = finiteDouble(area, "y", spawn.getY());
                Double z = finiteDouble(area, "z", spawn.getZ());
                if (x == null || y == null || z == null) {
                    return false;
                }
                center = new Location(player.getWorld(), x, y, z);
            }
            Double radius = finiteDouble(world, "radius", 100);
            return radius != null && center.distanceSquared(location) <= radius * radius;
        }
        Double x = finiteDouble(area, "x", 0);
        Double y = finiteDouble(area, "y", 0);
        Double z = finiteDouble(area, "z", 0);
        if (x == null || y == null || z == null) {
            return false;
        }
        double minX = Math.min(x, x2);
        double maxX = Math.max(x, x2);
        double minY = Math.min(y, y2);
        double maxY = Math.max(y, y2);
        double minZ = Math.min(z, z2);
        double maxZ = Math.max(z, z2);
        return location.getX() >= minX && location.getX() <= maxX
                && location.getY() >= minY && location.getY() <= maxY
                && location.getZ() >= minZ && location.getZ() <= maxZ;
    }

    private void activate(Player player, ConfigurationSection world) {
        if (player.getGameMode() == GameMode.CREATIVE && cfgBool("game_modes.disable_in_creative", true)) {
            return;
        }
        if (player.getGameMode() == GameMode.ADVENTURE && cfgBool("game_modes.disable_in_adventure", false)) {
            return;
        }
        player.setAllowFlight(true);
        player.setFlying(true);
        grantedFlight.add(player.getUniqueId());
        boostsUsed.put(player.getUniqueId(), 0);
        player.sendActionBar(msgComponent("activated"));
        if (world.getBoolean("boost.enabled", true) && world.getConfigurationSection("boost") != null
                && world.getConfigurationSection("boost").getBoolean("show_hint", true)) {
            player.sendMessage(msgComponent("press-to-boost"));
        }
    }

    /** Ends the module-granted flight and clears the per-flight boost counter. */
    private void deactivate(Player player) {
        // Both markers are ours, so both are cleared either way.
        boostsUsed.remove(player.getUniqueId());
        boolean ours = grantedFlight.remove(player.getUniqueId());
        if (player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR) {
            return; // those modes fly on their own, the flag was never needed
        }
        if (ours) {
            player.setFlying(false);
            player.setAllowFlight(false);
        }
    }

    /**
     * Takes back every flight grant this module handed out.
     *
     * <p>/samplese reload disables and re-enables in one tick. Without this the
     * allow-flight flag set by the module stayed on the player while the module that
     * knew it was ours was gone, so the next enable had no record to revoke and the
     * player kept survival flight until they happened to walk into the area again.
     */
    private void releaseAllGrants() {
        for (UUID id : new java.util.ArrayList<>(grantedFlight)) {
            Player player = plugin.getServer().getPlayer(id);
            if (player != null && player.getGameMode() != GameMode.CREATIVE
                    && player.getGameMode() != GameMode.SPECTATOR) {
                player.setFlying(false);
                player.setAllowFlight(false);
            }
            if (player != null) {
                stopVisualization(player);
            }
        }
        // Cancel anything left over for players who already went offline.
        for (org.bukkit.scheduler.BukkitTask task : visualizations.values()) {
            try {
                task.cancel();
            } catch (Exception ignored) {
                // scheduler already gone
            }
        }
        visualizations.clear();
        grantedFlight.clear();
        boostsUsed.clear();
    }

    @EventHandler
    public void onQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        // Logging out mid-flight would persist the granted allow-flight flag in the
        // player file, handing out permanent survival flight.
        deactivate(event.getPlayer());
        // per-flight state must not survive the session in any form
        boostsUsed.remove(event.getPlayer().getUniqueId());
        grantedFlight.remove(event.getPlayer().getUniqueId());
        stopVisualization(event.getPlayer());
    }

    @EventHandler
    public void onMove(PlayerMoveEvent event) {
        Player player = event.getPlayer();
        // Leaving the spawn area must end the granted flight - otherwise a player
        // keeps creative-style flight over the whole map in survival.
        if (grantedFlight.contains(player.getUniqueId())) {
            ConfigurationSection world = worldConfig(player);
            if (world == null || !inArea(player, world)) {
                // Armed-but-not-airborne counts too: the double-jump arm below sets
                // allow-flight while the player is still on the ground, and walking out
                // with that flag used to leave permanent survival flight behind.
                // deactivate() keeps creative/spectator flying and only drops our marker.
                deactivate(player);
                return;
            }
        }
        if (player.isFlying() || player.isGliding()) {
            return;
        }
        if (!player.isOnGround() || event.getTo() == null) {
            return;
        }
        ConfigurationSection world = worldConfig(player);
        if (world == null || !inArea(player, world)) {
            return;
        }
        if (player.isSneaking() && "sneak_jump".equalsIgnoreCase(activationMode(player))) {
            activate(player, world);
            return;
        }
        // Vanilla fires PlayerToggleFlightEvent only when allow-flight is set while the
        // player stands on the ground, so arm the flag as soon as they enter the area.
        if ("double_jump".equalsIgnoreCase(activationMode(player)) && !player.getAllowFlight()) {
            player.setAllowFlight(true);
            grantedFlight.add(player.getUniqueId());
        }
    }

    private String activationMode(Player player) {
        ConfigurationSection world = worldConfig(player);
        return world == null ? "double_jump" : world.getString("activation_mode", "double_jump");
    }

    @EventHandler
    public void onToggleGlide(EntityToggleGlideEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        if (event.isGliding()) {
            return;
        }
        ConfigurationSection world = worldConfig(player);
        if (world != null && inArea(player, world)) {
            // keep the spawn elytra "gliding" state alive while flying inside the area
            boostsUsed.putIfAbsent(player.getUniqueId(), 0);
        }
    }

    /**
     * {@code double_jump} is the default activation mode, but nothing implemented it:
     * a player pressing jump twice while on the ground never entered flight at all.
     * Minecraft toggles the allow-flight flag for exactly that gesture, so this is the
     * event to hook.
     */
    /**
     * Creative and spectator are allowed to fly on their own, so {@link #deactivate}
     * leaves them alone. That means a creative player who used the spawn elytra and
     * then switched to survival inside the area kept allow-flight and the flying flag -
     * onMove does not revoke it because they never left the area.
     */
    @EventHandler
    public void onGameModeChange(org.bukkit.event.player.PlayerGameModeChangeEvent event) {
        if (event.getNewGameMode() == GameMode.CREATIVE || event.getNewGameMode() == GameMode.SPECTATOR) {
            return;
        }
        Player player = event.getPlayer();
        if (!grantedFlight.contains(player.getUniqueId())) {
            return;
        }
        player.setFlying(false);
        player.setAllowFlight(false);
        grantedFlight.remove(player.getUniqueId());
        boostsUsed.remove(player.getUniqueId());
    }

    @EventHandler(ignoreCancelled = true)
    public void onToggleFlight(org.bukkit.event.player.PlayerToggleFlightEvent event) {
        Player player = event.getPlayer();
        if (!"double_jump".equalsIgnoreCase(activationMode(player))) {
            return;
        }
        ConfigurationSection world = worldConfig(player);
        if (world == null || !inArea(player, world)) {
            return;
        }
        // Consume the vanilla double-jump and hand the player to the module's own
        // flight handling; activate() re-grants the flight flag in a controlled way.
        event.setCancelled(true);
        activate(player, world);
    }

    @EventHandler
    public void onSneak(PlayerToggleSneakEvent event) {
        if (!event.isSneaking()) {
            return;
        }
        Player player = event.getPlayer();
        ConfigurationSection world = worldConfig(player);
        if (world == null || !inArea(player, world)) {
            return;
        }
        if (!player.isFlying() && !player.isGliding()) {
            return;
        }
        ConfigurationSection boost = world.getConfigurationSection("boost");
        if (boost == null || !boost.getBoolean("enabled", true)) {
            return;
        }
        int used = boostsUsed.getOrDefault(player.getUniqueId(), 0);
        int max = Math.max(1, boost.getInt("max_boosts", 1));
        if (used >= max) {
            return;
        }
        Double configuredStrength = finiteDouble(boost, "strength", 4.0);
        double strength = configuredStrength == null ? 4.0 : configuredStrength;
        Vector direction = "upward".equalsIgnoreCase(boost.getString("direction", "forward"))
                ? new Vector(0, strength, 0)
                : player.getLocation().getDirection().multiply(strength);
        player.setVelocity(direction);
        boostsUsed.put(player.getUniqueId(), used + 1);
        player.getWorld().playSound(player.getLocation(), Sound.ENTITY_FIREWORK_ROCKET_LAUNCH, 1.2f, 1.1f);
        player.getWorld().spawnParticle(Particle.FIREWORK, player.getLocation(), 24, 0.4, 0.4, 0.4, 0.08);
        if (cfgBool("messages.show_boost_activated", true)) {
            player.sendActionBar(msgComponent("boost-activated"));
        }
    }

    /** Running particle task per player, so re-running /spawnelytra visualize stops the old one. */
    private final Map<UUID, org.bukkit.scheduler.BukkitTask> visualizations = new java.util.concurrent.ConcurrentHashMap<>();

    /** Cancels a running particle preview, e.g. on logout or /spawnelytra visualize stop. */
    private void stopVisualization(Player player) {
        org.bukkit.scheduler.BukkitTask task = visualizations.remove(player.getUniqueId());
        if (task != null) {
            task.cancel();
        }
    }

    private void visualize(Player player) {
        ConfigurationSection world = worldConfig(player);
        if (world == null) {
            player.sendMessage(msgComponent("not-enabled-here"));
            return;
        }
        ConfigurationSection area = world.getConfigurationSection("spawn_area");
        if (area == null) {
            return;
        }
        int vertical = Math.max(4, cfgInt("visualization.vertical_range", 20));
        int step = Math.max(2, cfgInt("visualization.update_frequency", 10));
        Double x1 = finiteDouble(area, "x", player.getLocation().getX());
        Double y1 = finiteDouble(area, "y", player.getLocation().getY());
        Double z1 = finiteDouble(area, "z", player.getLocation().getZ());
        if (x1 == null || y1 == null || z1 == null) {
            stopVisualization(player);
            return;
        }
        Double x2 = finiteDouble(area, "x2", x1 + 50);
        Double z2 = finiteDouble(area, "z2", z1 + 50);
        if (x2 == null || z2 == null) {
            stopVisualization(player);
            return;
        }
        // Keep the particle overloads unambiguous: boxed Doubles can also match
        // Paper's generic particle-data overload when passed directly.
        double startX = x1;
        double startY = y1;
        double startZ = z1;
        double endX = x2;
        double endZ = z2;
        org.bukkit.scheduler.BukkitTask previous = visualizations.remove(player.getUniqueId());
        if (previous != null) {
            previous.cancel();
        }
        org.bukkit.scheduler.BukkitTask task = syncRepeat(0L, step, () -> {
            if (!player.isOnline()) {
                org.bukkit.scheduler.BukkitTask running = visualizations.remove(player.getUniqueId());
                if (running != null) {
                    running.cancel();
                }
                return;
            }
            for (double t = 0; t <= 1.0; t += 0.05) {
                double x = startX + (endX - startX) * t;
                double z = startZ + (endZ - startZ) * t;
                for (int dy = -vertical; dy <= vertical; dy += 4) {
                    player.spawnParticle(Particle.END_ROD, x, startY + dy, startZ, 1, 0, 0, 0, 0);
                    player.spawnParticle(Particle.END_ROD, startX, startY + dy, z, 1, 0, 0, 0, 0);
                    player.spawnParticle(Particle.END_ROD, endX, startY + dy, z, 1, 0, 0, 0, 0);
                    player.spawnParticle(Particle.END_ROD, x, startY + dy, endZ, 1, 0, 0, 0, 0);
                }
            }
        });
        visualizations.put(player.getUniqueId(), task);
    }
}
