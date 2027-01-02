package su.samplecraft.essentials.modules.gameplay;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.NotNull;
import su.samplecraft.essentials.SamplesEssentials;
import su.samplecraft.essentials.config.ModuleStorage;
import su.samplecraft.essentials.module.EssentialsModule;
import su.samplecraft.essentials.util.Text;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Merged from {@code FancyNpcs-2.12.1.jar} (net.fancyinnovations.fancynpcs).
 * <p>
 * NPCs with click actions. The original renders packet-based player NPCs, which
 * needs packetevents - that dependency stays standalone on this server, so this
 * port uses real, AI-less entities instead: same data model, same action system,
 * same commands, different renderer.
 * <p>
 * Kept from the original:
 * <ul>
 *   <li>NPC records with name, display name, entity type, location, glowing,
 *       collidable, turn-to-player distance, interaction cooldown, visibility
 *       distance, scale and per-trigger actions,</li>
 *   <li>triggers ANY_CLICK / RIGHT_CLICK / LEFT_CLICK,</li>
 *   <li>action types player_command, console_command, message, sound,</li>
 *   <li>the old {@code npcs.yml} format is migrated on first start, so existing
 *       NPCs keep their position and actions (PLAYER becomes a villager, because
 *       player-type fake entities are not available without packets).</li>
 * </ul>
 * Commands: {@code /npc ...} (aliases {@code fancynpcs}, {@code npcs}).
 */
public final class NpcsModule extends EssentialsModule implements Listener {

    private static final class Action {
        String trigger = "ANY_CLICK";
        String type = "player_command";
        String value = "";

        Action(String trigger, String type, String value) {
            this.trigger = trigger;
            this.type = type;
            this.value = value;
        }
    }

    private static final class Npc {
        String id;
        String name;
        String displayName;
        EntityType type = EntityType.VILLAGER;
        String world;
        double x;
        double y;
        double z;
        float yaw;
        float pitch;
        boolean glowing;
        boolean collidable = true;
        double turnToPlayerDistance = 5;
        double interactionCooldown = 0;
        double scale = 1;
        double visibilityDistance = -1;
        final List<Action> actions = new ArrayList<>();
        UUID entityId;
        /** Only changed values are written, leaving untouched legacy fields intact. */
        boolean dirty = true;
        boolean actionsDirty = true;

        /** stable map key for the visibility cache */
        String jKey() {
            return name.toLowerCase(Locale.ROOT);
        }

        Location location() {
            World bukkit = org.bukkit.Bukkit.getWorld(world);
            return bukkit == null ? null : new Location(bukkit, x, y, z, yaw, pitch);
        }
    }

    private final Map<String, Npc> npcs = new LinkedHashMap<>();
    private final Map<UUID, Long> lastInteraction = new LinkedHashMap<>();
    /** player uuid -> npc id -> currently hidden, so visibility packets only change on transitions */
    private final Map<UUID, Map<String, Boolean>> hidden = new LinkedHashMap<>();
    private ModuleStorage storage;
    /** Raw NPC ids which could not be decoded and therefore must remain untouched. */
    private final Set<String> unreadableNpcs = new LinkedHashSet<>();
    /** Ids loaded successfully (or created), which may be rewritten or deliberately deleted. */
    private final Set<String> managedNpcIds = new LinkedHashSet<>();
    private boolean invalidNpcRoot;

    public NpcsModule(SamplesEssentials plugin) {
        super("gameplay", "npcs", "FancyNpcs-2.12.1.jar",
                "NPCs with click actions, glowing, interaction cooldowns and distance visibility");
    }

    private org.bukkit.NamespacedKey npcKey;

    @Override
    protected void onEnable() {
        ensurePermission("samplese.npcs", "Use NPCs", PermissionDefault.TRUE);
        ensurePermission("samplese.npcs.admin", "Create and manage NPCs", PermissionDefault.OP);
        npcKey = new org.bukkit.NamespacedKey(plugin, "npc_id");
        ensureDefaultFile("config.yml");
        reloadConfig();
        ensureDefaultFile("npcs.yml");
        storage = new ModuleStorage(plugin, getModuleFolder(), "npcs.yml");
        load();
        command("npc", new NpcCommand());
        command("fancynpcs", new NpcCommand());
        command("npcs", new NpcCommand());
        onDisableHook(() -> {
            unbindCommands();
            despawnAll();
        });
        listen(this);
        long ticks = Math.max(40L, cfgInt("npc_update_visibility_interval", 20));
        syncRepeat(ticks, ticks, this::tick);
    }

    /* ------------------------------------------------------------------ */
    /* persistence                                                        */
    /* ------------------------------------------------------------------ */

    private boolean load() {
        if (storage == null) {
            return false;
        }
        // Always reload from disk. A malformed file is kept by ModuleStorage, and
        // the current live map is left alone until a complete new tree is available.
        storage.reload();
        if (storage.isUnreadable()) {
            plugin.getLogger().warning("NPCs: preserving unreadable npc file; reload aborted");
            return false;
        }
        YamlConfiguration yaml = storage.yaml();
        if (hasInvalidRoot(yaml)) {
            invalidNpcRoot = true;
            plugin.getLogger().warning("NPCs: npcs is not a YAML section; refusing to save");
            return false;
        }
        invalidNpcRoot = false;
        Map<String, Npc> loaded = new LinkedHashMap<>();
        Set<String> unreadable = new LinkedHashSet<>();
        Set<String> managed = new LinkedHashSet<>();
        ConfigurationSection root = yaml.getConfigurationSection("npcs");
        if (root != null) {
            for (String key : root.getKeys(false)) {
                try {
                    ConfigurationSection section = root.getConfigurationSection(key);
                    if (section == null) {
                        throw new IllegalArgumentException("NPC entry is not a YAML section");
                    }
                    Npc npc = readNpc(key, section);
                    String mapKey = npc.name.toLowerCase(Locale.ROOT);
                    if (loaded.containsKey(mapKey)) {
                        throw new IllegalArgumentException("duplicate NPC name");
                    }
                    loaded.put(mapKey, npc);
                    managed.add(key);
                } catch (Exception e) {
                    // Keep the complete raw entry for manual recovery. In particular,
                    // a later save must not turn a damaged entry into a deleted NPC.
                    unreadable.add(key);
                    plugin.getLogger().warning("NPCs: preserving unreadable entry '" + key + "': "
                            + e.getMessage());
                }
            }
        }
        // Do not despawn or clear the live set if parsing above failed.
        despawnAll();
        npcs.clear();
        npcs.putAll(loaded);
        unreadableNpcs.clear();
        unreadableNpcs.addAll(unreadable);
        managedNpcIds.clear();
        managedNpcIds.addAll(managed);
        plugin.getLogger().info("NPCs loaded: " + npcs.size());
        for (Npc npc : npcs.values()) {
            spawn(npc);
        }
        return true;
    }

    /** Reads one NPC without changing the live map or the underlying YAML. */
    private Npc readNpc(String key, ConfigurationSection section) {
        if (key.isBlank() || key.contains(".")) {
            throw new IllegalArgumentException("unsafe NPC id");
        }
        Npc npc = new Npc();
        npc.id = key;
        npc.name = section.getString("name", key);
        npc.displayName = section.getString("displayName", npc.name);
        if (npc.name == null || npc.name.isBlank() || npc.displayName == null) {
            throw new IllegalArgumentException("missing NPC name");
        }
        if (hasScalarChild(section, "location") || hasScalarChild(section, "actions")) {
            throw new IllegalArgumentException("location/actions is not a YAML section");
        }
        npc.world = section.getString("location.world", section.getString("world"));
        double x = section.getDouble("location.x", section.getDouble("x"));
        double y = section.getDouble("location.y", section.getDouble("y"));
        double z = section.getDouble("location.z", section.getDouble("z"));
        double yaw = section.getDouble("location.yaw", section.getDouble("yaw"));
        double pitch = section.getDouble("location.pitch", section.getDouble("pitch"));
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || !Double.isFinite(yaw) || !Double.isFinite(pitch)) {
            throw new IllegalArgumentException("non-finite location");
        }
        npc.x = x;
        npc.y = y;
        npc.z = z;
        npc.yaw = (float) yaw;
        npc.pitch = (float) pitch;
        npc.glowing = section.getBoolean("glowing", false);
        npc.collidable = section.getBoolean("collidable", true);
        double turnDistance = section.getDouble("turnToPlayerDistance", 5);
        double cooldown = section.getDouble("interactionCooldown", 0);
        double scale = section.getDouble("scale", 1);
        double visibility = section.getDouble("visibility_distance", -1);
        if (!Double.isFinite(turnDistance) || !Double.isFinite(cooldown)
                || !Double.isFinite(scale) || !Double.isFinite(visibility)) {
            plugin.getLogger().warning("NPC '" + key
                    + "': non-finite numeric setting, using defaults");
        }
        npc.turnToPlayerDistance = finiteOrDefault(turnDistance, 5);
        npc.interactionCooldown = finiteOrDefault(cooldown, 0);
        npc.scale = finiteOrDefault(scale, 1);
        npc.visibilityDistance = finiteOrDefault(visibility, -1);
        String typeName = section.getString("type", "VILLAGER");
        if (typeName == null) {
            throw new IllegalArgumentException("missing entity type");
        }
        if (typeName.equalsIgnoreCase("PLAYER")) {
            // packet-free renderer: fall back to a humanoid-shaped mob
            npc.type = EntityType.VILLAGER;
        } else {
            EntityType parsed = null;
            try {
                parsed = EntityType.valueOf(typeName.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                // Keep the existing packet-free fallback for unknown stored types.
            }
            npc.type = parsed == null || !parsed.isSpawnable() || !parsed.isAlive()
                    ? EntityType.VILLAGER : parsed;
        }
        ConfigurationSection actions = section.getConfigurationSection("actions");
        if (actions != null) {
            for (String trigger : actions.getKeys(false)) {
                if (trigger.contains(".")) {
                    throw new IllegalArgumentException("unsafe action trigger");
                }
                ConfigurationSection triggerSection = actions.getConfigurationSection(trigger);
                if (triggerSection == null) {
                    throw new IllegalArgumentException("action trigger is not a YAML section");
                }
                for (String actionKey : triggerSection.getKeys(false)) {
                    if (actionKey.contains(".")) {
                        throw new IllegalArgumentException("unsafe action id");
                    }
                    ConfigurationSection action = triggerSection.getConfigurationSection(actionKey);
                    if (action == null) {
                        throw new IllegalArgumentException("action is not a YAML section");
                    }
                    String actionType = action.getString("action", "player_command");
                    String value = action.getString("value", "");
                    if (actionType == null || value == null) {
                        throw new IllegalArgumentException("missing action data");
                    }
                    npc.actions.add(new Action(trigger.toUpperCase(Locale.ROOT), actionType, value));
                }
            }
        }
        if (npc.world == null || npc.world.isBlank()) {
            throw new IllegalArgumentException("missing NPC world");
        }
        npc.dirty = false;
        npc.actionsDirty = false;
        return npc;
    }

    private boolean save() {
        if (!canSave(storage, invalidNpcRoot)) {
            plugin.getLogger().warning("NPCs: refusing to save unreadable data");
            return false;
        }
        YamlConfiguration yaml = storage.yaml();
        if (hasInvalidRoot(yaml)) {
            invalidNpcRoot = true;
            plugin.getLogger().warning("NPCs: npcs is not a YAML section; refusing to save");
            return false;
        }
        Set<String> liveIds = new LinkedHashSet<>();
        // Preflight every destination before changing even the in-memory YAML tree.
        for (Npc npc : npcs.values()) {
            if (npc.id == null || npc.id.isBlank() || npc.id.contains(".")) {
                plugin.getLogger().warning("NPCs: refusing to save an unsafe NPC id");
                return false;
            }
            String path = "npcs." + npc.id;
            if (unreadableNpcs.contains(npc.id)
                    || (yaml.contains(path) && !managedNpcIds.contains(npc.id))
                    || (yaml.contains(path) && !(yaml.get(path) instanceof ConfigurationSection))) {
                plugin.getLogger().warning("NPCs: refusing to overwrite unreadable entry '" + npc.id + "'");
                return false;
            }
            liveIds.add(npc.id);
        }
        boolean changed = removeDeletedEntries(yaml, "npcs", unreadableNpcs, managedNpcIds, liveIds);
        for (Npc npc : npcs.values()) {
            String base = "npcs." + npc.id + ".";
            if (npc.dirty) {
                yaml.set(base + "name", npc.name);
                yaml.set(base + "displayName", npc.displayName);
                yaml.set(base + "type", npc.type.name());
                yaml.set(base + "location.world", npc.world);
                yaml.set(base + "location.x", npc.x);
                yaml.set(base + "location.y", npc.y);
                yaml.set(base + "location.z", npc.z);
                yaml.set(base + "location.yaw", npc.yaw);
                yaml.set(base + "location.pitch", npc.pitch);
                yaml.set(base + "glowing", npc.glowing);
                yaml.set(base + "collidable", npc.collidable);
                yaml.set(base + "turnToPlayerDistance", npc.turnToPlayerDistance);
                yaml.set(base + "interactionCooldown", npc.interactionCooldown);
                yaml.set(base + "scale", npc.scale);
                yaml.set(base + "visibility_distance", npc.visibilityDistance);
                changed = true;
            }
            if (npc.actionsDirty) {
                // Action edits intentionally replace the managed action list. Other
                // NPC fields, including legacy fields unknown to this port, stay raw.
                yaml.set(base + "actions", null);
                int index = 0;
                for (Action action : npc.actions) {
                    String actionBase = base + "actions." + action.trigger + "." + (++index) + ".";
                    yaml.set(actionBase + "action", action.type);
                    yaml.set(actionBase + "value", action.value);
                }
                changed = true;
            }
            managedNpcIds.add(npc.id);
        }
        if (!changed) {
            return true;
        }
        storage.save();
        if (storage.isUnreadable()) {
            return false;
        }
        for (Npc npc : npcs.values()) {
            npc.dirty = false;
            npc.actionsDirty = false;
        }
        return true;
    }

    /** The only circumstances in which the NPC writer may touch its storage. */
    static boolean canSave(ModuleStorage storage, boolean invalidRoot) {
        return storage != null && !storage.isUnreadable() && !invalidRoot;
    }

    /** True for a present scalar where a nested YAML section would otherwise be created. */
    static boolean hasScalarChild(ConfigurationSection parent, String path) {
        return parent.get(path) != null && parent.getConfigurationSection(path) == null;
    }

    /** A scalar root is not an empty NPC section and must never be replaced implicitly. */
    static boolean hasInvalidRoot(YamlConfiguration yaml) {
        return yaml.contains("npcs") && yaml.getConfigurationSection("npcs") == null;
    }

    /**
     * Removes only successfully managed entries which were deliberately deleted.
     * Unreadable and previously unknown raw entries are never candidates for removal.
     */
    static boolean removeDeletedEntries(YamlConfiguration yaml, String root, Set<String> preservedKeys,
                                        Set<String> managedKeys, Set<String> liveKeys) {
        ConfigurationSection section = yaml.getConfigurationSection(root);
        if (section == null) {
            return false;
        }
        boolean changed = false;
        for (String key : new ArrayList<>(section.getKeys(false))) {
            if (!preservedKeys.contains(key) && managedKeys.contains(key) && !liveKeys.contains(key)) {
                yaml.set(root + "." + key, null);
                changed = true;
            }
        }
        return changed;
    }

    /* ------------------------------------------------------------------ */
    /* entity handling                                                    */
    /* ------------------------------------------------------------------ */

    private void spawn(Npc npc) {
        Location location = npc.location();
        if (location == null) {
            return;
        }
        removeEntity(npc);
        Entity entity;
        try {
            entity = location.getWorld().spawnEntity(location, npc.type);
        } catch (Exception e) {
            plugin.getLogger().warning("Could not spawn NPC " + npc.name + ": " + e.getMessage());
            return;
        }
        entity.getPersistentDataContainer().set(npcKey, PersistentDataType.STRING, npc.id);
        entity.setPersistent(false);
        entity.setInvulnerable(true);
        entity.setSilent(true);
        entity.setCustomNameVisible(true);
        entity.customName(Text.parse(npc.displayName));
        if (entity instanceof LivingEntity living) {
            living.setAI(false);
            living.setCanPickupItems(false);
            living.setRemoveWhenFarAway(false);
            living.setCollidable(npc.collidable);
            living.setGlowing(npc.glowing);
            if (npc.scale > 0) {
                living.getAttribute(org.bukkit.attribute.Attribute.SCALE)
                        .setBaseValue(Math.min(4, Math.max(0.2, npc.scale)));
            }
            EntityEquipment equipment = living.getEquipment();
            if (equipment != null) {
                equipment.setItemInMainHand(new ItemStack(Material.AIR));
            }
        }
        npc.entityId = entity.getUniqueId();
    }

    private void removeEntity(Npc npc) {
        String key = npc.jKey();
        // drop cached visibility so a respawned entity is offered again
        for (Map<String, Boolean> perPlayer : hidden.values()) {
            perPlayer.remove(key);
        }
        if (npc.entityId == null) {
            return;
        }
        Entity entity = plugin.getServer().getEntity(npc.entityId);
        if (entity != null) {
            entity.remove();
        }
        npc.entityId = null;
    }

    private void despawnAll() {
        for (Npc npc : npcs.values()) {
            removeEntity(npc);
        }
    }

    private void tick() {
        for (Npc npc : npcs.values()) {
            if (npc.entityId == null) {
                spawn(npc);
                continue;
            }
            Entity entity = plugin.getServer().getEntity(npc.entityId);
            if (entity == null) {
                spawn(npc);
                continue;
            }
            // distance based visibility: only send packets when the state flips
            double maxDistance = npc.visibilityDistance > 0
                    ? npc.visibilityDistance
                    : cfgDouble("visibility_distance", 20);
            for (Player player : plugin.getServer().getOnlinePlayers()) {
                if (!player.getWorld().equals(entity.getWorld())) {
                    continue;
                }
                boolean shouldHide;
                if (maxDistance > 0) {
                    shouldHide = player.getLocation().distanceSquared(entity.getLocation())
                            > maxDistance * maxDistance;
                } else {
                    shouldHide = false;
                }
                Map<String, Boolean> perPlayer = hidden.computeIfAbsent(
                        player.getUniqueId(), uuid -> new LinkedHashMap<>());
                Boolean wasHidden = perPlayer.get(npc.jKey());
                if (wasHidden != null && wasHidden == shouldHide) {
                    continue;
                }
                if (shouldHide) {
                    player.hideEntity(plugin, entity);
                } else {
                    player.showEntity(plugin, entity);
                }
                perPlayer.put(npc.jKey(), shouldHide);
            }
            // turn to the closest player
            double turnDistance = npc.turnToPlayerDistance;
            if (turnDistance > 0) {
                Player closest = null;
                double best = turnDistance * turnDistance;
                for (Player player : entity.getWorld().getPlayers()) {
                    double distance = player.getLocation().distanceSquared(entity.getLocation());
                    if (distance <= best) {
                        best = distance;
                        closest = player;
                    }
                }
                if (closest != null) {
                    // only turn when the angle actually changed, to avoid a
                    // teleport (and its position packet) every interval
                    var direction = closest.getLocation().toVector()
                            .subtract(entity.getLocation().toVector());
                    if (direction.lengthSquared() > 1.0E-4) {
                        Location target = entity.getLocation().clone();
                        target.setDirection(direction);
                        if (Math.abs(target.getYaw() - entity.getLocation().getYaw()) > 5f) {
                            entity.teleport(target);
                        }
                    }
                }
            }
        }
    }

    private Npc npcOf(Entity entity) {
        if (entity == null) {
            return null;
        }
        String id = entity.getPersistentDataContainer().get(npcKey, PersistentDataType.STRING);
        if (id == null) {
            return null;
        }
        for (Npc npc : npcs.values()) {
            if (npc.id.equals(id)) {
                return npc;
            }
        }
        return null;
    }

    /* ------------------------------------------------------------------ */
    /* listeners                                                          */
    /* ------------------------------------------------------------------ */

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEntityEvent event) {
        Npc npc = npcOf(event.getRightClicked());
        if (npc == null) {
            return;
        }
        event.setCancelled(true);
        trigger(npc, event.getPlayer(), "RIGHT_CLICK");
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onAttack(EntityDamageByEntityEvent event) {
        Npc npc = npcOf(event.getEntity());
        if (npc == null) {
            return;
        }
        event.setCancelled(true);
        if (event.getDamager() instanceof Player player) {
            trigger(npc, player, "LEFT_CLICK");
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        lastInteraction.remove(event.getPlayer().getUniqueId());
        hidden.remove(event.getPlayer().getUniqueId());
    }

    private void trigger(Npc npc, Player player, String clicked) {
        if (npc.interactionCooldown > 0) {
            long now = System.currentTimeMillis();
            long last = lastInteraction.getOrDefault(player.getUniqueId(), 0L);
            long cooldownMillis = (long) (npc.interactionCooldown * 1000);
            if (now - last < cooldownMillis) {
                if (!cfgBool("disable_interaction_cooldown_message", false)) {
                    reply(player, "cooldown", "time",
                            String.valueOf((cooldownMillis - (now - last)) / 1000 + 1));
                }
                return;
            }
            lastInteraction.put(player.getUniqueId(), now);
        }
        boolean any = false;
        for (Action action : npc.actions) {
            if (action.trigger.equalsIgnoreCase(clicked) || action.trigger.equals("ANY_CLICK")) {
                execute(action, npc, player);
                any = true;
            }
        }
        if (!any && cfgBool("debug", false)) {
            plugin.getLogger().info("NPC " + npc.name + " has no action for " + clicked);
        }
    }

    private void execute(Action action, Npc npc, Player player) {
        String value = action.value
                .replace("%player%", player.getName())
                .replace("%npc%", npc.name);
        switch (action.type.toLowerCase(Locale.ROOT)) {
            case "player_command", "playercommand" -> player.performCommand(value);
            case "console_command", "consolecommand" -> plugin.getServer().dispatchCommand(
                    plugin.getServer().getConsoleSender(), value);
            case "message" -> player.sendMessage(Text.parse(value));
            case "sound" -> {
                try {
                    player.playSound(player.getLocation(), value.toLowerCase(Locale.ROOT), 1f, 1f);
                } catch (Exception e) {
                    plugin.getLogger().warning("Unknown sound for NPC " + npc.name + ": " + value);
                }
            }
            default -> plugin.getLogger().warning("Unsupported NPC action type: " + action.type);
        }
    }

    /* ------------------------------------------------------------------ */
    /* command                                                            */
    /* ------------------------------------------------------------------ */

    private final class NpcCommand implements CommandExecutor, TabCompleter {
        @Override
        public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command,
                                 @NotNull String label, String @NotNull [] args) {
            if (args.length == 0) {
                sendHelp(sender);
                return true;
            }
            String sub = args[0].toLowerCase(Locale.ROOT);
            if (sub.equals("list")) {
                reply(sender, "list-header", "count", String.valueOf(npcs.size()));
                for (Npc npc : npcs.values()) {
                    sender.sendMessage(Text.parse(msg("list-entry", "npc", npc.name,
                            "type", npc.type.name(), "world", npc.world)));
                }
                return true;
            }
            if (!sender.hasPermission("samplese.npcs.admin")) {
                reply(sender, "no-permission");
                return true;
            }
            switch (sub) {
                case "create" -> create(sender, args);
                case "remove", "delete" -> remove(sender, args);
                case "teleport", "tp" -> teleport(sender, args);
                case "here", "teleporthere" -> here(sender, args);
                case "displayname", "rename" -> displayName(sender, args);
                case "type" -> type(sender, args);
                case "glowing" -> toggle(sender, args, "glowing");
                case "collidable" -> toggle(sender, args, "collidable");
                case "cooldown", "interactioncooldown" -> cooldown(sender, args);
                case "turntoplayer", "turntoplayerdistance" -> turnToPlayer(sender, args);
                case "visibilitydistance" -> visibilityDistance(sender, args);
                case "scale" -> scale(sender, args);
                case "action" -> action(sender, args);
                case "save" -> {
                    if (save()) {
                        reply(sender, "saved");
                    } else {
                        reply(sender, "save-failed");
                    }
                }
                case "reload" -> {
                    reloadConfig();
                    if (load()) {
                        reply(sender, "reloaded", "count", String.valueOf(npcs.size()));
                    } else {
                        reply(sender, "reload-failed");
                    }
                }
                default -> sendHelp(sender);
            }
            return true;
        }

        private void sendHelp(CommandSender sender) {
            for (String line : cfgStringList("help-lines")) {
                sender.sendMessage(Text.parse(line));
            }
        }

        private Npc find(CommandSender sender, String[] args) {
            if (args.length < 2) {
                reply(sender, "usage", "usage", "/npc " + args[0] + " <name>");
                return null;
            }
            Npc npc = npcs.get(args[1].toLowerCase(Locale.ROOT));
            if (npc == null) {
                reply(sender, "not-found", "npc", args[1]);
            }
            return npc;
        }

        private void create(CommandSender sender, String[] args) {
            if (!(sender instanceof Player player)) {
                reply(sender, "player-only");
                return;
            }
            if (args.length < 2) {
                reply(sender, "usage", "usage", "/npc create <name> [type]");
                return;
            }
            if (npcs.containsKey(args[1].toLowerCase(Locale.ROOT))) {
                reply(sender, "already-exists", "npc", args[1]);
                return;
            }
            EntityType type = EntityType.VILLAGER;
            if (args.length >= 3) {
                try {
                    type = EntityType.valueOf(args[2].toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException e) {
                    reply(sender, "unknown-type", "type", args[2]);
                    return;
                }
            }
            if (!type.isSpawnable() || !type.isAlive()) {
                reply(sender, "unknown-type", "type", type.name());
                return;
            }
            Npc npc = new Npc();
            npc.id = UUID.randomUUID().toString();
            npc.name = args[1];
            npc.displayName = args[1];
            npc.type = type;
            Location location = player.getLocation();
            npc.world = location.getWorld().getName();
            npc.x = location.getX();
            npc.y = location.getY();
            npc.z = location.getZ();
            npc.yaw = location.getYaw();
            npc.pitch = location.getPitch();
            npc.glowing = cfgBool("glowing-by-default", false);
            npcs.put(npc.name.toLowerCase(Locale.ROOT), npc);
            spawn(npc);
            save();
            reply(sender, "created", "npc", npc.name, "type", npc.type.name());
        }

        private void remove(CommandSender sender, String[] args) {
            Npc npc = find(sender, args);
            if (npc == null) {
                return;
            }
            removeEntity(npc);
            npcs.remove(npc.name.toLowerCase(Locale.ROOT));
            save();
            reply(sender, "removed", "npc", npc.name);
        }

        private void teleport(CommandSender sender, String[] args) {
            Npc npc = find(sender, args);
            if (npc == null) {
                return;
            }
            if (!(sender instanceof Player player)) {
                reply(sender, "player-only");
                return;
            }
            player.teleportAsync(npc.location());
            reply(sender, "teleported", "npc", npc.name);
        }

        private void here(CommandSender sender, String[] args) {
            Npc npc = find(sender, args);
            if (npc == null) {
                return;
            }
            if (!(sender instanceof Player player)) {
                reply(sender, "player-only");
                return;
            }
            Location location = player.getLocation();
            npc.world = location.getWorld().getName();
            npc.x = location.getX();
            npc.y = location.getY();
            npc.z = location.getZ();
            npc.yaw = location.getYaw();
            npc.pitch = location.getPitch();
            npc.dirty = true;
            spawn(npc);
            save();
            reply(sender, "moved", "npc", npc.name);
        }

        private void displayName(CommandSender sender, String[] args) {
            Npc npc = find(sender, args);
            if (npc == null) {
                return;
            }
            if (args.length < 3) {
                reply(sender, "usage", "usage", "/npc displayName <name> <text>");
                return;
            }
            npc.displayName = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length));
            npc.dirty = true;
            Entity entity = npc.entityId == null ? null : plugin.getServer().getEntity(npc.entityId);
            if (entity != null) {
                entity.customName(Text.parse(npc.displayName));
                entity.setCustomNameVisible(true);
            }
            save();
            reply(sender, "displayname-set", "npc", npc.name);
        }

        private void type(CommandSender sender, String[] args) {
            Npc npc = find(sender, args);
            if (npc == null) {
                return;
            }
            if (args.length < 3) {
                reply(sender, "usage", "usage", "/npc type <name> <entitytype>");
                return;
            }
            EntityType type;
            try {
                type = EntityType.valueOf(args[2].toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                reply(sender, "unknown-type", "type", args[2]);
                return;
            }
            if (!type.isSpawnable() || !type.isAlive()) {
                reply(sender, "unknown-type", "type", type.name());
                return;
            }
            npc.type = type;
            npc.dirty = true;
            spawn(npc);
            save();
            reply(sender, "type-set", "npc", npc.name, "type", type.name());
        }

        private void toggle(CommandSender sender, String[] args, String flag) {
            Npc npc = find(sender, args);
            if (npc == null) {
                return;
            }
            boolean state;
            if (args.length >= 3) {
                state = Boolean.parseBoolean(args[2]);
            } else {
                state = !(flag.equals("glowing") ? npc.glowing : npc.collidable);
            }
            if (flag.equals("glowing")) {
                npc.glowing = state;
            } else {
                npc.collidable = state;
            }
            npc.dirty = true;
            Entity entity = npc.entityId == null ? null : plugin.getServer().getEntity(npc.entityId);
            if (entity instanceof LivingEntity living) {
                living.setGlowing(npc.glowing);
                living.setCollidable(npc.collidable);
            }
            save();
            reply(sender, "flag-set", "npc", npc.name, "flag", flag,
                    "value", String.valueOf(state));
        }

        private void cooldown(CommandSender sender, String[] args) {
            Npc npc = find(sender, args);
            if (npc == null) {
                return;
            }
            if (args.length < 3) {
                reply(sender, "usage", "usage", "/npc cooldown <name> <seconds>");
                return;
            }
            try {
                Double seconds = finiteDouble(args[2]);
                if (seconds == null) {
                    reply(sender, "usage", "usage", "/npc cooldown <name> <seconds>");
                    return;
                }
                npc.interactionCooldown = Math.max(0, seconds);
                npc.dirty = true;
            } catch (NumberFormatException e) {
                reply(sender, "usage", "usage", "/npc cooldown <name> <seconds>");
                return;
            }
            save();
            reply(sender, "cooldown-set", "npc", npc.name, "value", args[2]);
        }

        private void turnToPlayer(CommandSender sender, String[] args) {
            Npc npc = find(sender, args);
            if (npc == null) {
                return;
            }
            if (args.length < 3) {
                reply(sender, "usage", "usage", "/npc turnToPlayer <name> <distance>");
                return;
            }
            try {
                Double distance = finiteDouble(args[2]);
                if (distance == null) {
                    reply(sender, "usage", "usage", "/npc turnToPlayer <name> <distance>");
                    return;
                }
                npc.turnToPlayerDistance = Math.max(0, distance);
                npc.dirty = true;
            } catch (NumberFormatException e) {
                reply(sender, "usage", "usage", "/npc turnToPlayer <name> <distance>");
                return;
            }
            save();
            reply(sender, "turn-set", "npc", npc.name, "value", args[2]);
        }

        /**
         * Parses a numeric argument, rejecting {@code NaN} and the infinities.
         *
         * <p>{@link Double#parseDouble} accepts all three. They are worse here than a
         * plain bad number because these fields are persisted: a NaN survives the save
         * and comes back on the next start. Comparisons against NaN are always false,
         * so e.g. an unlimited visibility range would quietly ignore the configured
         * limit.
         *
         * @return the value, or {@code null} when the argument is not a finite number
         */
        private Double finiteDouble(String raw) {
            try {
                double value = Double.parseDouble(raw);
                return Double.isFinite(value) ? value : null;
            } catch (NumberFormatException e) {
                return null;
            }
        }

        private void visibilityDistance(CommandSender sender, String[] args) {
            Npc npc = find(sender, args);
            if (npc == null) {
                return;
            }
            if (args.length < 3) {
                reply(sender, "usage", "usage", "/npc visibilityDistance <name> <blocks>");
                return;
            }
            try {
                Double range = finiteDouble(args[2]);
                if (range == null) {
                    reply(sender, "usage", "usage", "/npc visibilityDistance <name> <blocks>");
                    return;
                }
                npc.visibilityDistance = range;
                npc.dirty = true;
            } catch (NumberFormatException e) {
                reply(sender, "usage", "usage", "/npc visibilityDistance <name> <blocks>");
                return;
            }
            save();
            reply(sender, "visibility-set", "npc", npc.name, "value", args[2]);
        }

        private void scale(CommandSender sender, String[] args) {
            Npc npc = find(sender, args);
            if (npc == null) {
                return;
            }
            if (args.length < 3) {
                reply(sender, "usage", "usage", "/npc scale <name> <scale>");
                return;
            }
            try {
                Double scale = finiteDouble(args[2]);
                if (scale == null) {
                    reply(sender, "usage", "usage", "/npc scale <name> <scale>");
                    return;
                }
                npc.scale = Math.min(4, Math.max(0.2, scale));
                npc.dirty = true;
            } catch (NumberFormatException e) {
                reply(sender, "usage", "usage", "/npc scale <name> <scale>");
                return;
            }
            spawn(npc);
            save();
            reply(sender, "scale-set", "npc", npc.name, "value", String.valueOf(npc.scale));
        }

        private void action(CommandSender sender, String[] args) {
            Npc npc = find(sender, args);
            if (npc == null) {
                return;
            }
            if (args.length < 3) {
                reply(sender, "usage", "usage",
                        "/npc action <name> <add|remove|list> [trigger] [type] [value]");
                return;
            }
            String mode = args[2].toLowerCase(Locale.ROOT);
            if (mode.equals("list")) {
                if (npc.actions.isEmpty()) {
                    reply(sender, "action-empty", "npc", npc.name);
                    return;
                }
                int index = 0;
                for (Action action : npc.actions) {
                    sender.sendMessage(Text.parse(msg("action-entry",
                            "index", String.valueOf(++index), "trigger", action.trigger,
                            "type", action.type, "value", action.value)));
                }
                return;
            }
            if (mode.equals("remove")) {
                if (args.length < 4) {
                    reply(sender, "usage", "usage", "/npc action <name> remove <index>");
                    return;
                }
                int index;
                try {
                    index = Integer.parseInt(args[3]) - 1;
                } catch (NumberFormatException e) {
                    reply(sender, "usage", "usage", "/npc action <name> remove <index>");
                    return;
                }
                if (index < 0 || index >= npc.actions.size()) {
                    reply(sender, "action-invalid-index");
                    return;
                }
                npc.actions.remove(index);
                npc.actionsDirty = true;
                save();
                reply(sender, "action-removed", "npc", npc.name);
                return;
            }
            if (!mode.equals("add")) {
                reply(sender, "usage", "usage",
                        "/npc action <name> <add|remove|list> [trigger] [type] [value]");
                return;
            }
            String trigger = args.length >= 4 ? args[3].toUpperCase(Locale.ROOT) : "ANY_CLICK";
            if (!List.of("ANY_CLICK", "RIGHT_CLICK", "LEFT_CLICK").contains(trigger)) {
                reply(sender, "unknown-trigger", "trigger", args[3]);
                return;
            }
            String type = args.length >= 5 ? args[4].toLowerCase(Locale.ROOT) : "player_command";
            if (!List.of("player_command", "console_command", "message", "sound").contains(type)) {
                reply(sender, "unknown-action", "type", args[4]);
                return;
            }
            if (args.length < 6) {
                reply(sender, "usage", "usage",
                        "/npc action <name> add <trigger> <type> <value>");
                return;
            }
            String value = String.join(" ", java.util.Arrays.copyOfRange(args, 5, args.length));
            npc.actions.add(new Action(trigger, type, value));
            npc.actionsDirty = true;
            save();
            reply(sender, "action-added", "npc", npc.name);
        }

        @Override
        public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command,
                                          @NotNull String alias, String @NotNull [] args) {
            if (args.length == 1) {
                List<String> options = new ArrayList<>(List.of("create", "remove", "list", "tp",
                        "here", "displayName", "type", "glowing", "collidable", "cooldown",
                        "turnToPlayer", "visibilityDistance", "scale", "action", "save", "reload"));
                String prefix = args[0].toLowerCase(Locale.ROOT);
                options.removeIf(option -> !option.toLowerCase(Locale.ROOT).startsWith(prefix));
                return options;
            }
            if (args.length == 2) {
                List<String> names = new ArrayList<>();
                npcs.values().forEach(npc -> names.add(npc.name));
                return names;
            }
            if (args.length == 3 && args[0].equalsIgnoreCase("action")) {
                return List.of("add", "remove", "list");
            }
            if (args.length == 4 && args[0].equalsIgnoreCase("action")) {
                return List.of("ANY_CLICK", "RIGHT_CLICK", "LEFT_CLICK");
            }
            if (args.length == 5 && args[0].equalsIgnoreCase("action")) {
                return List.of("player_command", "console_command", "message", "sound");
            }
            if (args.length == 3 && (args[0].equalsIgnoreCase("glowing")
                    || args[0].equalsIgnoreCase("collidable"))) {
                return List.of("true", "false");
            }
            return List.of();
        }
    }

    private void reply(CommandSender target, String key, String... kv) {
        target.sendMessage(Text.parse(msg(key, kv)));
    }
}
