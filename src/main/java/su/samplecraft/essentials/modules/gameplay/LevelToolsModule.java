package su.samplecraft.essentials.modules.gameplay;

import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.NotNull;
import su.samplecraft.essentials.SamplesEssentials;
import su.samplecraft.essentials.module.EssentialsModule;
import su.samplecraft.essentials.util.Text;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Merged from {@code LevelTools-2.1.2.jar} (me.byteful.plugin.leveltools).
 * <p>
 * Faithful subset of the original profile engine (the original is a full
 * profile-driven framework; everything that drives gameplay is ported):
 * <ul>
 *   <li>item profiles: material lists, {@code max_level}, {@code trigger_profiles},
 *       {@code reward_profile}, {@code display_profile} — all read from
 *       {@code gameplay/leveltools/item_profiles.yml},</li>
 *   <li>trigger profiles: {@code BLOCK_BREAK} (pickaxes/axes/shovels),
 *       {@code ENTITY_KILL} (swords/bows/…) and {@code FISHING} with
 *       {@code xp_modifier} random ranges, per-material overrides and blacklists
 *       ({@code trigger_profiles.yml}),</li>
 *   <li>XP formula {@code level_xp_formula} (default {@code 100 + {current_level} * 100}),
 *       {@code playerPlacedBlocks} rule, level-up sound,</li>
 *   <li>rewards on level-up from {@code reward_profiles.yml} with the original handlers
 *       {@code command}, {@code player-command}, {@code enchant}, {@code enchant2},
 *       {@code enchant3}, {@code attribute},</li>
 *   <li>display profiles: lore lines (default shows Level and a progress bar) and the
 *       action-bar progress ({@code display_profiles.yml}),</li>
 *   <li>{@code /leveltools} with {@code reload}, {@code resetall <player>},
 *       {@code resethand [player]} (LevelToolsCommand).</li>
 * </ul>
 * Level/XP live in the item's persistent data container and are stored as
 * {@code "level"} and {@code "xp"} tags, so combining items works like the original
 * {@code anvil_combine} mode (default {@code ADD_BOTH} for lore-less merges).
 */
public final class LevelToolsModule extends EssentialsModule implements Listener {

    private record XpRange(double min, double max) {
        double roll() {
            return max <= min ? min : ThreadLocalRandom.current().nextDouble(min, max);
        }
    }

    private static final class TriggerProfile {
        String name;
        String type;
        XpRange defaultRange = new XpRange(1, 1);
        Map<String, XpRange> custom = new HashMap<>();
        String filterType = "";
        List<String> filter = new ArrayList<>();

        XpRange rangeFor(String key) {
            return custom.getOrDefault(key, defaultRange);
        }

        boolean blocked(String key) {
            if (key == null) {
                return false;
            }
            boolean listed = filter.stream().anyMatch(entry -> entry.equalsIgnoreCase(key));
            if ("BLACKLIST".equalsIgnoreCase(filterType)) {
                return listed;
            }
            if ("WHITELIST".equalsIgnoreCase(filterType)) {
                return !listed;
            }
            return false;
        }
    }

    private static final class ItemProfile {
        String name;
        List<String> materials = new ArrayList<>();
        List<String> triggers = new ArrayList<>();
        String reward = "";
        String display = "default";
        int maxLevel = 100;
    }

    private final Map<String, ItemProfile> itemProfiles = new HashMap<>();
    private final Map<Material, ItemProfile> byMaterial = new HashMap<>();
    private final Map<String, TriggerProfile> triggerProfiles = new HashMap<>();
    private final Map<String, Map<Integer, List<String>>> rewardProfiles = new HashMap<>();

    private NamespacedKey levelKey;
    private NamespacedKey xpKey;
    /**
     * The {@code level_xp_formula} after load-time validation, or {@code null} when the
     * configured one is unusable and the built-in requirement applies.
     *
     * <p>Validated once instead of on every evaluation: {@code requiredXp} runs from a
     * repeating action-bar refresh, so a formula that is broken at only some levels used
     * to write a warning for every player every two seconds, forever.
     */
    private String xpFormula;

    public LevelToolsModule(SamplesEssentials plugin) {
        super("gameplay", "leveltools", "LevelTools-2.1.2.jar", "Items gain XP/levels from mining, combat and fishing with rewards");
    }

    @Override
    protected void onEnable() {
        ensurePermission("samplese.leveltools", "Use LevelTools", org.bukkit.permissions.PermissionDefault.TRUE);
        ensurePermission("samplese.leveltools.admin", "Administer LevelTools", org.bukkit.permissions.PermissionDefault.OP);
        levelKey = new NamespacedKey(plugin, "leveltools_level");
        xpKey = new NamespacedKey(plugin, "leveltools_xp");
        loadProfiles();
        validateXpFormula();
        loadPlacedBlocks();
        LevelToolsCommand handler = new LevelToolsCommand();
        command("leveltools", handler);
        command("lt", handler);
        onDisableHook(this::unbindCommands);
        onDisableHook(this::savePlacedBlocks);
        listen(this);
        syncRepeat(40L, 40L, this::refreshActionBars);
        // a crash must not lose the protection, so the set is flushed periodically
        asyncRepeat(20L * 60L, 20L * 60L, this::savePlacedBlocks);
    }

    /* ------------------------------------------------------------------ */
    /* profiles                                                           */
    /* ------------------------------------------------------------------ */

    private void loadProfiles() {
        itemProfiles.clear();
        byMaterial.clear();
        triggerProfiles.clear();
        rewardProfiles.clear();

        var itemFile = org.bukkit.configuration.file.YamlConfiguration
                .loadConfiguration(ensureDefaultFile("item_profiles.yml"));
        var itemSection = itemFile.getConfigurationSection("profiles");
        if (itemSection != null) {
            for (String key : itemSection.getKeys(false)) {
                ItemProfile profile = new ItemProfile();
                profile.name = key;
                profile.materials = itemSection.getStringList(key + ".materials");
                profile.triggers = itemSection.getStringList(key + ".trigger_profiles");
                profile.reward = itemSection.getString(key + ".reward_profile", "");
                profile.display = itemSection.getString(key + ".display_profile", "default");
                profile.maxLevel = itemSection.getInt(key + ".max_level", 100);
                itemProfiles.put(key, profile);
                for (String raw : profile.materials) {
                    try {
                        byMaterial.put(Material.valueOf(raw.toUpperCase(Locale.ROOT)), profile);
                    } catch (IllegalArgumentException ignored) {
                        // unknown material
                    }
                }
            }
        }

        var triggerFile = org.bukkit.configuration.file.YamlConfiguration
                .loadConfiguration(ensureDefaultFile("trigger_profiles.yml"));
        var triggerSection = triggerFile.getConfigurationSection("profiles");
        if (triggerSection != null) {
            for (String key : triggerSection.getKeys(false)) {
                TriggerProfile profile = new TriggerProfile();
                profile.name = key;
                profile.type = triggerSection.getString(key + ".type", "BLOCK_BREAK");
                profile.defaultRange = readRange(triggerSection, key + ".xp_modifier.default");
                var custom = triggerSection.getConfigurationSection(key + ".xp_modifier.custom");
                if (custom != null) {
                    for (String customKey : custom.getKeys(false)) {
                        profile.custom.put(customKey, readRange(custom, customKey));
                    }
                }
                profile.filterType = triggerSection.getString(key + ".filter.type", "");
                profile.filter = triggerSection.getStringList(key + ".filter.list");
                triggerProfiles.put(key, profile);
            }
        }

        var rewardFile = org.bukkit.configuration.file.YamlConfiguration
                .loadConfiguration(ensureDefaultFile("reward_profiles.yml"));
        var rewardSection = rewardFile.getConfigurationSection("profiles");
        if (rewardSection != null) {
            for (String key : rewardSection.getKeys(false)) {
                var levels = rewardSection.getConfigurationSection(key + ".levels");
                Map<Integer, List<String>> byLevel = new HashMap<>();
                if (levels != null) {
                    for (String levelKey : levels.getKeys(false)) {
                        try {
                            byLevel.put(Integer.parseInt(levelKey), levels.getStringList(levelKey));
                        } catch (NumberFormatException ignored) {
                            // not a level
                        }
                    }
                }
                rewardProfiles.put(key, byLevel);
            }
        }
    }

    private XpRange readRange(org.bukkit.configuration.ConfigurationSection section, String path) {
        double min = section.getDouble(path + ".min", 1.0);
        double max = section.getDouble(path + ".max", 1.0);
        if (!Double.isFinite(min) || !Double.isFinite(max)) {
            // nextDouble(min, max) rejects non-finite bounds, and an infinite XP gain
            // would otherwise let one trigger walk the item through every level.
            plugin.getLogger().warning("Level tools: XP range '" + path
                    + "' contains a non-finite value, using 1..1");
            return new XpRange(1.0, 1.0);
        }
        return new XpRange(min, max);
    }

    /* ------------------------------------------------------------------ */
    /* item data                                                          */
    /* ------------------------------------------------------------------ */

    private int level(ItemStack item) {
        if (item == null || item.getItemMeta() == null) {
            return 0;
        }
        PersistentDataContainer data = item.getItemMeta().getPersistentDataContainer();
        return data.getOrDefault(levelKey, PersistentDataType.INTEGER, 1) - 1;
    }

    private double xp(ItemStack item) {
        if (item == null || item.getItemMeta() == null) {
            return 0;
        }
        return item.getItemMeta().getPersistentDataContainer()
                .getOrDefault(xpKey, PersistentDataType.DOUBLE, 0.0);
    }

    private void setLevel(ItemStack item, int level) {
        if (item.getItemMeta() == null) {
            return;
        }
        ItemMeta meta = item.getItemMeta();
        meta.getPersistentDataContainer().set(levelKey, PersistentDataType.INTEGER, Math.max(0, level) + 1);
        item.setItemMeta(meta);
    }

    private void setXp(ItemStack item, double value) {
        if (item.getItemMeta() == null) {
            return;
        }
        ItemMeta meta = item.getItemMeta();
        meta.getPersistentDataContainer().set(xpKey, PersistentDataType.DOUBLE, Math.max(0, value));
        item.setItemMeta(meta);
    }

    /* ------------------------------------------------------------------ */
    /* anvil merging                                                      */
    /* ------------------------------------------------------------------ */

    /**
     * Merges the tool stats of both anvil inputs according to
     * {@code anvil_combine}: {@code ADD_BOTH}, {@code HIGHER_OF_BOTH} or
     * {@code LOWER_OF_BOTH}. Only fires when both slots hold a tool we track.
     */
    @org.bukkit.event.EventHandler(ignoreCancelled = true)
    public void onPrepareAnvil(org.bukkit.event.inventory.PrepareAnvilEvent event) {
        org.bukkit.inventory.AnvilInventory inventory = event.getInventory();
        ItemStack first = inventory.getItem(0);
        ItemStack second = inventory.getItem(1);
        if (first == null || second == null) {
            return;
        }
        if (!isTracked(first) || !isTracked(second)) {
            return;
        }
        int levelA = level(first);
        int levelB = level(second);
        double xpA = xp(first);
        double xpB = xp(second);
        String mode = cfgString("anvil_combine", "ADD_BOTH").trim().toUpperCase(Locale.ROOT);
        int level;
        double xp;
        switch (mode) {
            case "HIGHER_OF_BOTH" -> {
                level = Math.max(levelA, levelB);
                xp = levelA == levelB ? Math.max(xpA, xpB) : (level == levelA ? xpA : xpB);
            }
            case "LOWER_OF_BOTH" -> {
                level = Math.min(levelA, levelB);
                xp = levelA == levelB ? Math.min(xpA, xpB) : (level == levelA ? xpA : xpB);
            }
            default -> {
                level = levelA + levelB;
                xp = xpA + xpB;
            }
        }
        ItemStack result = event.getResult();
        if (result == null || result.getType().isAir()) {
            return;
        }
        setLevel(result, level);
        setXp(result, xp);
        event.setResult(result);
    }

    /** True when the item carries our level marker. */
    private boolean isTracked(ItemStack item) {
        if (item == null || item.getItemMeta() == null) {
            return false;
        }
        return item.getItemMeta().getPersistentDataContainer().has(levelKey, PersistentDataType.INTEGER);
    }

    /**
     * Checks the configured {@code level_xp_formula} once, across the levels a profile can
     * reach, and stores the usable form or {@code null}.
     *
     * <p>Checking every level rather than a few spot values matters: a formula can be
     * perfectly fine at 1, 10 and 100 and still divide by zero at 37. Checking once rather
     * than per evaluation matters because {@link #requiredXp} is called from a repeating
     * refresh - a per-call warning would fill the log.
     */
    private void validateXpFormula() {
        String configured = cfgString("level_xp_formula", "100 + {current_level} * 100");
        String substituted = renderFormula(configured, 1);
        try {
            su.samplecraft.essentials.util.Formula.evaluate(substituted);
        } catch (RuntimeException e) {
            plugin.getLogger().warning("level_xp_formula '" + configured + "' could not be read ("
                    + e.getMessage() + "), using the built-in requirement");
            xpFormula = null;
            return;
        }
        int highest = 1;
        for (ItemProfile profile : itemProfiles.values()) {
            highest = Math.max(highest, Math.max(1, profile.maxLevel));
        }
        int failing = su.samplecraft.essentials.util.Formula.firstUnusableLevel(
                level -> renderFormula(configured, level), 1, highest);
        if (failing >= 0) {
            // A well-formed formula can still divide by zero: that yields Infinity, and
            // 0/0 yields NaN. Neither throws, and both would make the level-up comparison
            // false forever - the player simply stops levelling. A requirement of zero is
            // just as bad in the other direction: the loop would empty one reward per
            // iteration and jump the player to the maximum level in a single tick.
            plugin.getLogger().warning("level_xp_formula '" + configured + "' is not usable at level "
                    + failing + " (" + renderFormula(configured, failing) + "), using the built-in requirement");
            xpFormula = null;
            return;
        }
        xpFormula = configured;
    }

    private static String renderFormula(String formula, int currentLevel) {
        return formula.replace("{current_level}", String.valueOf(currentLevel));
    }

    /** Evaluates the validated {@code level_xp_formula}, e.g. {@code 100 + 1 * 100}. */
    private double requiredXp(int currentLevel) {
        String formula = xpFormula;
        if (formula == null) {
            return defaultRequirement(currentLevel);
        }
        try {
            double needed = su.samplecraft.essentials.util.Formula.evaluate(
                    renderFormula(formula, currentLevel));
            // The load-time check covered every level a profile allows, but a profile's
            // max_level can be raised by a reload that skips validation, and an integer
            // level can arrive from a corrupted item - so the per-call answer still has
            // to be sane.
            return su.samplecraft.essentials.util.Requirements.isUsable(needed)
                    ? needed : defaultRequirement(currentLevel);
        } catch (RuntimeException e) {
            return defaultRequirement(currentLevel);
        }
    }

    /** The built-in requirement, used whenever the configured formula is unusable. */
    private static double defaultRequirement(int currentLevel) {
        return 100 + currentLevel * 100.0;
    }

    /* ------------------------------------------------------------------ */
    /* XP gain                                                            */
    /* ------------------------------------------------------------------ */

    private void grantXp(Player player, ItemStack item, ItemProfile profile, String triggerType, String key) {
        if (item == null || profile == null) {
            return;
        }
        int level = level(item);
        if (level >= profile.maxLevel) {
            return;
        }
        double gained = 0;
        for (String triggerName : profile.triggers) {
            TriggerProfile trigger = triggerProfiles.get(triggerName);
            if (trigger == null || !trigger.type.equalsIgnoreCase(triggerType) || trigger.blocked(key)) {
                continue;
            }
            gained += trigger.rangeFor(key).roll();
        }
        if (gained <= 0) {
            return;
        }
        double current = xp(item) + gained;
        double needed = requiredXp(level);
        boolean leveled = false;
        while (current >= needed && level < profile.maxLevel) {
            current -= needed;
            level++;
            leveled = true;
            applyRewards(player, item, profile, level);
            needed = requiredXp(level);
        }
        setLevel(item, level);
        setXp(item, current);
        applyDisplay(player, item, profile, level, current, needed);
        if (leveled) {
            playLevelUpSound(player);
        }
    }

    private void applyRewards(Player player, ItemStack item, ItemProfile profile, int level) {
        Map<Integer, List<String>> rewards = rewardProfiles.get(profile.reward);
        if (rewards == null) {
            return;
        }
        List<String> actions = rewards.get(level);
        if (actions == null) {
            return;
        }
        for (String action : actions) {
            String[] parts = action.trim().split("\\s+");
            if (parts.length < 2) {
                continue;
            }
            String handler = parts[0].toLowerCase(Locale.ROOT);
            boolean numericHandler = handler.equals("enchant") || handler.equals("enchant2")
                    || handler.equals("enchant3") || handler.equals("attribute");
            if (numericHandler && parts.length < 3) {
                plugin.getLogger().warning("Level tools: reward for level " + level
                        + " is missing a numeric argument: '" + action + "', skipping that line");
                continue;
            }
            try {
                switch (handler) {
                    case "command" -> plugin.getServer().dispatchCommand(
                            plugin.getServer().getConsoleSender(),
                            action.substring(parts[0].length()).trim()
                                    .replace("%player%", player.getName()));
                    case "player-command" -> player.performCommand(action.substring(parts[0].length()).trim());
                    case "enchant", "enchant2", "enchant3" -> {
                        Integer enchantLevel = parseRewardInt(parts[2]);
                        if (enchantLevel == null) {
                            plugin.getLogger().warning("Level tools: reward for level " + level
                                    + " has an invalid enchant level '" + parts[2]
                                    + "', skipping that line");
                            continue;
                        }
                        applyEnchant(item, parts[1], enchantLevel, handler);
                    }
                    case "attribute" -> {
                        if (item.getItemMeta() != null) {
                            org.bukkit.attribute.Attribute attribute = null;
                            for (org.bukkit.attribute.Attribute candidate : org.bukkit.Registry.ATTRIBUTE) {
                                String keyName = candidate.getKey().getKey();
                                if (keyName.equalsIgnoreCase(parts[1].replace("generic.", ""))
                                        || keyName.equalsIgnoreCase(parts[1])) {
                                    attribute = candidate;
                                    break;
                                }
                            }
                            if (attribute != null) {
                                // "NaN" parses without an exception and would become the item's
                                // attribute value - a weapon that deals NaN damage, silently.
                                Double parsedAmount = parseRewardDouble(parts[2]);
                                if (parsedAmount == null) {
                                    // Logged, not thrown: the catch around the whole switch
                                    // deliberately ignores broken reward lines, so a throw would
                                    // vanish without a trace.
                                    plugin.getLogger().warning("Level tools: reward for level " + level
                                            + " has an invalid attribute amount '" + parts[2]
                                            + "', skipping that line");
                                    continue;
                                }
                                double amount = parsedAmount;
                                ItemMeta meta = item.getItemMeta();
                                meta.addAttributeModifier(attribute, new org.bukkit.attribute.AttributeModifier(
                                        new NamespacedKey(plugin, "leveltools_" + level),
                                        amount,
                                        org.bukkit.attribute.AttributeModifier.Operation.ADD_NUMBER,
                                        org.bukkit.inventory.EquipmentSlotGroup.MAINHAND));
                                item.setItemMeta(meta);
                            }
                        }
                    }
                    default -> {
                        // unknown handler, ignored like the original
                    }
                }
            } catch (Exception ignored) {
                // broken reward line
            }
        }
    }

    /** Parses an enchant level without letting a malformed reward line escape as an exception. */
    static Integer parseRewardInt(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return Integer.valueOf(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Parses a finite attribute amount; NaN and infinities are not usable item values. */
    static Double parseRewardDouble(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            double value = Double.parseDouble(raw.trim());
            return Double.isFinite(value) ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void applyEnchant(ItemStack item, String enchantName, int level, String mode) {
        Enchantment enchantment = null;
        try {
            enchantment = Registry.ENCHANTMENT.get(NamespacedKey.minecraft(enchantName.toLowerCase(Locale.ROOT)));
        } catch (Exception ignored) {
            // unknown enchantment
        }
        if (enchantment == null) {
            try {
                enchantment = Registry.ENCHANTMENT.get(NamespacedKey.fromString(enchantName.toLowerCase(Locale.ROOT)));
            } catch (Exception ignored) {
                // unknown enchantment key
            }
        }
        if (enchantment == null) {
            return;
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return;
        }
        int existing = meta.getEnchantLevel(enchantment);
        int newLevel = switch (mode) {
            case "enchant3" -> existing + level;
            case "enchant2" -> Math.max(existing, level);
            default -> level;
        };
        meta.addEnchant(enchantment, newLevel, true);
        item.setItemMeta(meta);
    }

    private void playLevelUpSound(Player player) {
        String sound = cfgString("level_up_sound.sound", "ENTITY_PLAYER_LEVELUP");
        if (sound == null || sound.isBlank() || sound.equalsIgnoreCase("null")) {
            return;
        }
        try {
            player.playSound(player.getLocation(), org.bukkit.Sound.valueOf(sound.toUpperCase(Locale.ROOT)),
                    (float) cfgDouble("level_up_sound.volume", 1.0),
                    (float) cfgDouble("level_up_sound.pitch", 1.0));
        } catch (IllegalArgumentException ignored) {
            // unknown sound
        }
    }

    /* ------------------------------------------------------------------ */
    /* display                                                            */
    /* ------------------------------------------------------------------ */

    private void applyDisplay(Player player, ItemStack item, ItemProfile profile, int level, double xp, double needed) {
        var displayFile = org.bukkit.configuration.file.YamlConfiguration
                .loadConfiguration(ensureDefaultFile("display_profiles.yml"));
        String path = "profiles." + profile.display;
        List<String> loreLines = displayFile.getStringList(path + ".lore.lines");
        boolean loreEnabled = displayFile.getBoolean(path + ".lore.enabled", true);
        if (loreEnabled && !loreLines.isEmpty() && item.getItemMeta() != null) {
            ItemMeta meta = item.getItemMeta();
            List<Component> lore = new ArrayList<>();
            for (String line : loreLines) {
                lore.add(Text.parse(displayReplace(line, item, level, xp, needed, displayFile, path)));
            }
            meta.lore(lore);
            item.setItemMeta(meta);
        }
        String nameFormat = displayFile.getString(path + ".name.text", "");
        if (displayFile.getBoolean(path + ".name.enabled", false) && item.getItemMeta() != null) {
            ItemMeta meta = item.getItemMeta();
            meta.displayName(Text.parse(displayReplace(nameFormat, item, level, xp, needed, displayFile, path)));
            item.setItemMeta(meta);
        }
    }

    private String displayReplace(String raw, ItemStack item, int level, double xp, double needed,
                                  org.bukkit.configuration.file.YamlConfiguration displayFile, String path) {
        String itemName = item.getItemMeta() != null && item.getItemMeta().hasDisplayName()
                ? Text.plain(item.getItemMeta().displayName())
                : item.getType().name().toLowerCase(Locale.ROOT).replace('_', ' ');
        return raw
                .replace("{level}", String.valueOf(level))
                .replace("{xp}", String.valueOf((int) xp))
                .replace("{max_xp}", String.valueOf((int) needed))
                .replace("{xp_formatted}", formatXp(xp))
                .replace("{max_xp_formatted}", formatXp(needed))
                .replace("{item}", itemName)
                .replace("{progress_bar}", progressBar(displayFile, path, xp, needed));
    }

    private String formatXp(double value) {
        if (value >= 1_000_000_000) {
            return String.format("%.1fB", value / 1_000_000_000);
        }
        if (value >= 1_000_000) {
            return String.format("%.1fM", value / 1_000_000);
        }
        if (value >= 1_000) {
            return String.format("%.1fK", value / 1_000);
        }
        return String.valueOf((int) value);
    }

    private String progressBar(org.bukkit.configuration.file.YamlConfiguration displayFile, String path,
                               double xp, double needed) {
        int total = Math.max(1, displayFile.getInt(path + ".progress_bar.total_bars", 50));
        String symbol = displayFile.getString(path + ".progress_bar.bar_symbol", "|");
        String prefix = displayFile.getString(path + ".progress_bar.prefix_symbol", "[");
        String suffix = displayFile.getString(path + ".progress_bar.suffix_symbol", "]");
        String completedColor = displayFile.getString(path + ".progress_bar.completed_color", "e");
        String placeholderColor = displayFile.getString(path + ".progress_bar.placeholder_color", "7");
        double ratio = needed <= 0 ? 1 : Math.max(0, Math.min(1, xp / needed));
        int completed = (int) Math.round(ratio * total);
        return "&8" + prefix + "&" + completedColor + symbol.repeat(completed)
                + "&" + placeholderColor + symbol.repeat(Math.max(0, total - completed)) + "&8" + suffix;
    }

    private void refreshActionBars() {
        var displayFile = org.bukkit.configuration.file.YamlConfiguration
                .loadConfiguration(ensureDefaultFile("display_profiles.yml"));
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            ItemStack item = player.getInventory().getItemInMainHand();
            ItemProfile profile = byMaterial.get(item.getType());
            if (profile == null) {
                continue;
            }
            String path = "profiles." + profile.display;
            if (!displayFile.getBoolean(path + ".action_bar.enabled", true)) {
                continue;
            }
            String template = displayFile.getString(path + ".action_bar.text", "");
            int level = level(item);
            double xp = xp(item);
            double needed = requiredXp(level);
            player.sendActionBar(Text.parse(displayReplace(template, item, level, xp, needed, displayFile, path)));
        }
    }

    /* ------------------------------------------------------------------ */
    /* events                                                             */
    /* ------------------------------------------------------------------ */

    @EventHandler(ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        Player player = event.getPlayer();
        ItemStack item = player.getInventory().getItemInMainHand();
        ItemProfile profile = byMaterial.get(item.getType());
        if (profile == null) {
            return;
        }
        if (!cfgBool("playerPlacedBlocks", false) && placedBlocks.contains(event.getBlock().getLocation())) {
            return;
        }
        grantXp(player, item, profile, "BLOCK_BREAK", event.getBlock().getType().name());
    }

    /**
     * Player-placed blocks. Persisted to {@code data/placed-blocks.yml} because the
     * rule only means something across a restart: without it every previously placed
     * block counts as natural again and could be farmed for XP after a reboot.
     */
    private final java.util.Set<org.bukkit.Location> placedBlocks = java.util.concurrent.ConcurrentHashMap.newKeySet();
    // written from the main thread, read by the async save task
    private volatile boolean placedDirty;

    @EventHandler(ignoreCancelled = true)
    public void onPlace(org.bukkit.event.block.BlockPlaceEvent event) {
        if (placedBlocks.add(event.getBlock().getLocation())) {
            placedDirty = true;
        }
    }

    /* ------------------------------------------------------------------ */
    /* placed-block persistence                                           */
    /* ------------------------------------------------------------------ */

    private java.io.File placedFile() {
        return new java.io.File(getModuleFolder(), "data/placed-blocks.yml");
    }

    private void loadPlacedBlocks() {
        placedBlocks.clear();
        placedDirty = false;
        java.io.File file = placedFile();
        if (!file.isFile()) {
            importLegacyPlacedBlocks();
            return;
        }
        org.bukkit.configuration.file.YamlConfiguration yaml =
                org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(file);
        for (String key : yaml.getKeys(false)) {
            org.bukkit.Location location = parseKey(key);
            if (location != null) {
                placedBlocks.add(location);
            }
        }
        plugin.getLogger().info("Placed blocks loaded: " + placedBlocks.size());
    }

    /**
     * Reads the old {@code LevelTools/placed_blocks.db} (SQLite) once, so the
     * protection survives the migration instead of resetting on day one.
     */
    private void importLegacyPlacedBlocks() {
        java.io.File legacy = new java.io.File(plugin.getDataFolder().getParentFile(),
                "LevelTools/placed_blocks.db");
        if (!legacy.isFile()) {
            return;
        }
        int imported = 0;
        java.sql.Connection connection = null;
        try {
            connection = java.sql.DriverManager.getConnection(
                    "jdbc:sqlite:" + legacy.getAbsolutePath());
            try (java.sql.Statement statement = connection.createStatement();
                 java.sql.ResultSet rows = statement.executeQuery(
                         "SELECT world, x, y, z FROM placed_blocks")) {
                while (rows.next()) {
                    org.bukkit.World world = plugin.getServer().getWorld(rows.getString(1));
                    if (world == null) {
                        continue;
                    }
                    placedBlocks.add(new org.bukkit.Location(world,
                            rows.getInt(2), rows.getInt(3), rows.getInt(4)));
                    imported++;
                }
            }
            placedDirty = true;
            savePlacedBlocks();
            plugin.getLogger().info("Imported " + imported + " placed blocks from LevelTools");
        } catch (Throwable t) {
            plugin.getLogger().info("Could not import LevelTools placed blocks: " + t.getMessage());
        } finally {
            if (connection != null) {
                try {
                    connection.close();
                } catch (Exception ignored) {
                    // nothing left to do
                }
            }
        }
    }

    private void savePlacedBlocks() {
        if (!placedDirty && placedFile().isFile()) {
            return;
        }
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        for (org.bukkit.Location location : placedBlocks) {
            yaml.set(key(location), true);
        }
        try {
            java.io.File file = placedFile();
            if (file.getParentFile() != null && !file.getParentFile().isDirectory()) {
                file.getParentFile().mkdirs();
            }
            yaml.save(file);
            placedDirty = false;
        } catch (Exception e) {
            plugin.getLogger().warning("Could not save placed blocks: " + e.getMessage());
        }
    }

    private static String key(org.bukkit.Location location) {
        return location.getWorld().getName() + "|" + location.getBlockX()
                + "|" + location.getBlockY() + "|" + location.getBlockZ();
    }

    private org.bukkit.Location parseKey(String key) {
        String[] parts = key.split("\\|");
        if (parts.length != 4) {
            return null;
        }
        org.bukkit.World world = plugin.getServer().getWorld(parts[0]);
        if (world == null) {
            return null;
        }
        try {
            return new org.bukkit.Location(world,
                    Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onKill(EntityDeathEvent event) {
        Player killer = event.getEntity().getKiller();
        if (killer == null) {
            return;
        }
        ItemStack item = killer.getInventory().getItemInMainHand();
        ItemProfile profile = byMaterial.get(item.getType());
        if (profile == null) {
            return;
        }
        grantXp(killer, item, profile, "ENTITY_KILL", event.getEntityType().name());
    }

    @EventHandler(ignoreCancelled = true)
    public void onFish(PlayerFishEvent event) {
        if (event.getState() != PlayerFishEvent.State.CAUGHT_FISH) {
            return;
        }
        Player player = event.getPlayer();
        ItemStack item = player.getInventory().getItemInMainHand();
        ItemProfile profile = byMaterial.get(item.getType());
        if (profile == null) {
            return;
        }
        grantXp(player, item, profile, "FISHING", "FISH");
    }

    /* ------------------------------------------------------------------ */
    /* command (LevelToolsCommand)                                        */
    /* ------------------------------------------------------------------ */

    private final class LevelToolsCommand implements org.bukkit.command.CommandExecutor, org.bukkit.command.TabCompleter {
        @Override
        public boolean onCommand(@NotNull org.bukkit.command.CommandSender sender,
                                 @NotNull org.bukkit.command.Command command,
                                 @NotNull String label, String @NotNull [] args) {
            if (args.length == 0) {
                sender.sendMessage(msgComponent("help-header"));
                sender.sendMessage(msgComponent("help-reload"));
                sender.sendMessage(msgComponent("help-resetall"));
                sender.sendMessage(msgComponent("help-resethand"));
                return true;
            }
            if (!sender.hasPermission("samplese.leveltools.admin")) {
                sender.sendMessage(plugin.getLang().component("no-permission"));
                return true;
            }
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "reload" -> {
                    reloadConfig();
                    loadProfiles();
                    // Re-validated because the formula may have changed and the profile
                    // max_levels it is checked against certainly may have.
                    validateXpFormula();
                    sender.sendMessage(msgComponent("reloaded"));
                }
                case "resetall" -> {
                    if (args.length < 2) {
                        sender.sendMessage(msgComponent("usage"));
                        return true;
                    }
                    Player target = plugin.getServer().getPlayerExact(args[1]);
                    if (target == null) {
                        sender.sendMessage(msgComponent("player-not-found", "player", args[1]));
                        return true;
                    }
                    int count = 0;
                    for (ItemStack item : target.getInventory().getContents()) {
                        if (item != null && byMaterial.containsKey(item.getType())) {
                            if (item.getItemMeta() != null) {
                                ItemMeta meta = item.getItemMeta();
                                meta.getPersistentDataContainer().remove(levelKey);
                                meta.getPersistentDataContainer().remove(xpKey);
                                meta.lore(null);
                                item.setItemMeta(meta);
                            }
                            count++;
                        }
                    }
                    sender.sendMessage(msgComponent("reset-all", "player", target.getName(), "count", String.valueOf(count)));
                }
                case "resethand" -> {
                    Player target = sender instanceof Player player ? player : null;
                    if (args.length > 1) {
                        target = plugin.getServer().getPlayerExact(args[1]);
                    }
                    if (target == null) {
                        sender.sendMessage(msgComponent("player-not-found",
                                "player", args.length > 1 ? args[1] : "?"));
                        return true;
                    }
                    ItemStack item = target.getInventory().getItemInMainHand();
                    if (!byMaterial.containsKey(item.getType())) {
                        sender.sendMessage(msgComponent("item-not-tool"));
                        return true;
                    }
                    if (item.getItemMeta() != null) {
                        ItemMeta meta = item.getItemMeta();
                        meta.getPersistentDataContainer().remove(levelKey);
                        meta.getPersistentDataContainer().remove(xpKey);
                        meta.lore(null);
                        item.setItemMeta(meta);
                    }
                    sender.sendMessage(msgComponent("reset-hand", "player", target.getName()));
                }
                case "info" -> {
                    Player target = sender instanceof Player player ? player : null;
                    ItemStack item = target == null ? null : target.getInventory().getItemInMainHand();
                    ItemProfile profile = item == null ? null : byMaterial.get(item.getType());
                    if (profile == null) {
                        sender.sendMessage(msgComponent("item-not-tool"));
                        return true;
                    }
                    sender.sendMessage(msgComponent("info",
                            "profile", profile.name,
                            "level", String.valueOf(level(item)),
                            "xp", formatXp(xp(item)),
                            "max_xp", formatXp(requiredXp(level(item))),
                            "max_level", String.valueOf(profile.maxLevel)));
                }
                default -> sender.sendMessage(msgComponent("usage"));
            }
            return true;
        }

        @Override
        public List<String> onTabComplete(@NotNull org.bukkit.command.CommandSender sender,
                                          @NotNull org.bukkit.command.Command command,
                                          @NotNull String alias, String @NotNull [] args) {
            if (args.length == 1) {
                return List.of("reload", "resetall", "resethand", "info");
            }
            if (args.length == 2) {
                return plugin.getServer().getOnlinePlayers().stream().map(Player::getName).toList();
            }
            return List.of();
        }
    }
}
