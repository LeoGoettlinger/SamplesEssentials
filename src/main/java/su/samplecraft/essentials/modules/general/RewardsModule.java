package su.samplecraft.essentials.modules.general;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.NotNull;
import su.samplecraft.essentials.SamplesEssentials;
import su.samplecraft.essentials.config.ModuleStorage;
import su.samplecraft.essentials.module.EssentialsModule;
import su.samplecraft.essentials.util.Text;
import su.samplecraft.essentials.util.Items;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Merged from {@code LushRewards-3.3.2.jar} (org.lushplugins.lushrewards).
 * <p>
 * Ported modules (the original supports more types, these are the ones configured
 * on the old server):
 * <ul>
 *   <li>{@code daily-rewards} — streak mode: one reward per day, a missed day resets
 *       the streak (or resets to {@code reset-days-at}), {@code allow-reward-stacking},
 *       {@code upcoming-category} display, the {@code default} fallback day and
 *       {@code reward-mode: streak},</li>
 *   <li>{@code playtime-rewards} / {@code playtime-rewards-daily} — goals are granted
 *       when a player reaches {@code play-minutes}; {@code repeat} and
 *       {@code repeats-until} support repeated goals, the check runs every
 *       {@code refresh-time} minutes and resets every {@code reset-playtime-at} days
 *       ({@code 0} disables the reset),</li>
 *   <li>GUI: one button per day with {@code display-item} material/amount/lore and the
 *       claimed/unclaimed placeholders, click claims all claimable rewards, rewards
 *       of type {@code item} are given directly (+ {@code redeem-sound}),</li>
 *   <li>{@code /rewards} opens the daily GUI, {@code /rewards claim},
 *       {@code /rewards gui [module]}, {@code /rewards reload},
 *       {@code /rewards edit-user <module> reset|set-days|set-streak <player>},
 *       {@code /rewards set-playtime <minutes> <player>} (admin),</li>
 *   <li>reminder broadcast every {@code reminder-period} seconds when rewards are
 *       claimable (config {@code reminder} message, optional sound).</li>
 * </ul>
 * <p>Date-based daily collections, the separate global-playtime module and the
 * original advanced GUI templates are not ported yet; their keys must not be
 * mistaken for implemented switches.</p>
 */
public final class RewardsModule extends EssentialsModule implements Listener {

    private static final class RewardDefinition {
        int amount = 1;
        int priority = 0;
        Material material = Material.CHEST;
        List<String> lore = new ArrayList<>();
        String sound = "";
        /** Reward category used for the GUI icon and the upcoming marker. */
        String category = "";
        final List<ItemStack> rewards = new ArrayList<>();
    }

    private final Map<Integer, RewardDefinition> dailyRewards = new HashMap<>();
    /** daily-rewards.yml, the file that actually holds reward-mode and stacking. */
    private org.bukkit.configuration.file.YamlConfiguration dailyFile;
    private final RewardDefinition defaultDaily = new RewardDefinition();
    private final List<TimedGoal> playtimeGoals = new ArrayList<>();
    private org.bukkit.configuration.file.YamlConfiguration playtimeFile;
    private int playtimeRefreshMinutes = 1;
    private int playtimeResetDays = 1;
    private boolean playtimeNotifications = true;
    private final Map<UUID, PlayerData> data = new ConcurrentHashMap<>();
    private final Map<UUID, String> openGuis = new ConcurrentHashMap<>();

    private record TimedGoal(int minutes, int repeat, Integer repeatsUntil, RewardDefinition definition) {
        long amountAvailableAt(long playtime) {
            return RewardsModule.amountAvailableAt(playtime, minutes, repeat, repeatsUntil);
        }
    }

    private static final class PlayerData {
        int day = 1;
        int streak = 0;
        long lastClaim = 0L;
        long playtimeMinutesToday = 0L;
        long playtimeTotalMinutes = 0L;
        long joinTime = 0L;
        long dayStart = 0L;
        /** Number of rewards already granted for each sorted playtime-goal index. */
        final Map<Integer, Long> claimedGoalCounts = new HashMap<>();
        /** Relative playtime already claimed by the legacy daily module. */
        long legacyClaimedPlaytime = 0L;
        boolean legacyPlaytimeCurrent = false;
    }

    private ModuleStorage storage;

    public RewardsModule(SamplesEssentials plugin) {
        super("general", "rewards", "LushRewards-3.3.2.jar", "Daily streak rewards and playtime reward goals with GUI");
    }

    @Override
    protected void onEnable() {
        ensurePermission("samplese.rewards", "Use /rewards", org.bukkit.permissions.PermissionDefault.TRUE);
        ensurePermission("samplese.rewards.admin", "Edit reward data", org.bukkit.permissions.PermissionDefault.OP);
        storage = new ModuleStorage(plugin, getDataFolder(), "users.yml");
        loadDefinitions();
        loadData();
        command("rewards", new RewardsCommand());
        onDisableHook(() -> {
            unbindCommands();
            saveData();
            // per-view menu state; the views themselves are closed by disable()
            openGuis.clear();
        });
        listen(this);
        int refresh = playtimeRefreshMinutes;
        if (refresh > 0) {
            syncRepeat(refresh * 1200L, refresh * 1200L, this::tickPlaytime);
        }
        int reminder = cfgInt("reminder-period", 1800);
        if (reminder > 0) {
            syncRepeat(reminder * 20L, reminder * 20L, this::sendReminder);
        }
        // players already online (plugin reload) start counting from now
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            data.computeIfAbsent(player.getUniqueId(), k -> new PlayerData()).joinTime = System.currentTimeMillis();
        }
    }

    /* ------------------------------------------------------------------ */
    /* definitions                                                        */
    /* ------------------------------------------------------------------ */

    private void loadDefinitions() {
        dailyRewards.clear();
        playtimeGoals.clear();
        dailyFile = org.bukkit.configuration.file.YamlConfiguration
                .loadConfiguration(ensureDefaultFile("daily-rewards.yml"));
        var dailySection = dailyFile.getConfigurationSection("daily-rewards");
        if (dailySection != null) {
            for (String key : dailySection.getKeys(false)) {
                RewardDefinition definition = readDefinition(dailySection, key);
                if (key.equalsIgnoreCase("default")) {
                    copyInto(definition, defaultDaily);
                } else {
                    Integer day = dailyDay(dailySection, key);
                    if (day == null || day <= 0) {
                        plugin.getLogger().warning("Rewards: skipping daily reward '" + key
                                + "' without a valid positive on-day-num");
                        continue;
                    }
                    dailyRewards.put(day, definition);
                }
            }
        }
        playtimeFile = org.bukkit.configuration.file.YamlConfiguration
                .loadConfiguration(ensureDefaultFile("playtime-rewards.yml"));
        // The original reads these settings from the module file. Keep the main-config
        // values as fallbacks for configurations created by the first port.
        playtimeRefreshMinutes = playtimeFile.getInt("refresh-time", cfgInt("refresh-time", 1));
        playtimeResetDays = playtimeFile.getInt("reset-playtime-at", cfgInt("reset-playtime-at", 1));
        playtimeNotifications = playtimeFile.getBoolean("enable-notifications", true);
        List<Map<?, ?>> goals = playtimeFile.getMapList("goals");
        for (int goalIndex = 0; goalIndex < goals.size(); goalIndex++) {
            Map<?, ?> raw = goals.get(goalIndex);
            Object minutesRaw = raw == null ? null : raw.get("play-minutes");
            Integer minutes = parsePlayMinutes(minutesRaw);
            if (minutes == null) {
                plugin.getLogger().warning("Rewards: skipping playtime goal " + (goalIndex + 1)
                        + " with invalid play-minutes '" + minutesRaw + "'");
                continue;
            }
            Integer repeat = raw.containsKey("repeat") ? parsePlayMinutes(raw.get("repeat")) : 0;
            Integer repeatsUntil = raw.containsKey("repeats-until")
                    ? parsePlayMinutes(raw.get("repeats-until")) : null;
            if (repeat == null || (raw.containsKey("repeats-until") && repeatsUntil == null)) {
                plugin.getLogger().warning("Rewards: skipping playtime goal " + (goalIndex + 1)
                        + " with invalid repeat/repeats-until");
                continue;
            }
            try {
                RewardDefinition definition = new RewardDefinition();
                Map<?, ?> display = raw.get("display-item") instanceof Map<?, ?> map ? map : Map.of();
                String displayMaterial = display.get("material") == null ? "clock" : String.valueOf(display.get("material"));
                definition.material = material(displayMaterial);
                definition.amount = display.get("amount") instanceof Number n ? n.intValue() : 1;
                if (raw.get("rewards") instanceof List<?> rewardList) {
                    for (Object entry : rewardList) {
                        if (entry instanceof Map<?, ?> reward && "item".equals(String.valueOf(reward.get("type")))) {
                            ItemStack item = new ItemStack(material(String.valueOf(reward.get("material"))),
                                    reward.get("amount") instanceof Number n ? n.intValue() : 1);
                            definition.rewards.add(item);
                        }
                    }
                }
                playtimeGoals.add(new TimedGoal(minutes, repeat, repeatsUntil, definition));
            } catch (IllegalArgumentException e) {
                // ItemStack rejects invalid amounts/materials. Only that expected
                // configuration failure is skipped; programming errors stay visible.
                plugin.getLogger().warning("Rewards: skipping broken playtime goal " + (goalIndex + 1)
                        + ": " + e.getMessage());
            }
        }
        playtimeGoals.sort(java.util.Comparator.comparingInt(TimedGoal::minutes));
    }

    /**
     * Reads a playtime goal without silently truncating or overflowing it.
     *
     * <p>SnakeYAML may produce an Integer, Long, Double or a String depending on the
     * file. Numeric values must be finite, integral and inside the int range; strings
     * use the same integer syntax as the other reward commands. Zero and negative
     * finite values are retained for compatibility with existing configurations.
     */
    static Integer parsePlayMinutes(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number number) {
            double value = number.doubleValue();
            if (!Double.isFinite(value) || value != Math.rint(value)
                    || value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
                return null;
            }
            return number.intValue();
        }
        try {
            return Integer.valueOf(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Number of rewards a goal has made available at {@code playtime}.
     *
     * <p>Without {@code repeat}, a goal is a one-shot reward. A positive repeat
     * frequency grants once at the start and then at every frequency. As in the
     * original collection, specifying only {@code repeats-until} implies a frequency
     * of one. The calculation uses long arithmetic so a corrupted or very large
     * playtime cannot wrap around and grant a negative number of rewards.
     */
    static long amountAvailableAt(long playtime, int startMinute, int repeat, Integer repeatsUntil) {
        if (playtime < startMinute) {
            return 0;
        }
        int frequency = repeat != 0 ? repeat : (repeatsUntil == null ? 0 : 1);
        if (frequency <= 0) {
            return 1;
        }
        long end = repeatsUntil == null ? playtime : Math.min(playtime, repeatsUntil.longValue());
        if (end < startMinute) {
            return 0;
        }
        long distance = end - startMinute;
        if (distance < 0) { // subtraction overflow: the result is still saturated
            return Long.MAX_VALUE;
        }
        long periods = distance / frequency;
        return periods >= Long.MAX_VALUE ? Long.MAX_VALUE : periods + 1;
    }

    /**
     * Number of rewards the old LushRewards collection had made available at a
     * relative playtime. Unlike the merged one-shot rule, the old module used a
     * strict {@code startMinute < playtime} check for one-shot goals. Keeping that
     * distinction here prevents an imported claim timestamp from paying a goal twice.
     */
    static long legacyAmountAvailableAt(long playtime, int startMinute, int repeat,
                                        Integer repeatsUntil) {
        if (playtime < startMinute) {
            return 0;
        }
        int frequency = repeat != 0 ? repeat : (repeatsUntil == null ? 0 : 1);
        if (frequency <= 0) {
            return playtime > startMinute ? 1 : 0;
        }
        long end = repeatsUntil == null ? playtime : Math.min(playtime, repeatsUntil.longValue());
        if (end < startMinute) {
            return 0;
        }
        long distance;
        try {
            distance = Math.subtractExact(end, (long) startMinute);
        } catch (ArithmeticException e) {
            return Long.MAX_VALUE;
        }
        long periods = distance / frequency;
        return periods >= Long.MAX_VALUE ? Long.MAX_VALUE : periods + 1;
    }

    static Integer dailyDay(org.bukkit.configuration.ConfigurationSection root, String key) {
        String day = root.getString(key + ".on-day-num");
        if (day != null) {
            return parsePlayMinutes(day);
        }
        // Numeric keys were accepted by the first port; keep them working while the
        // original day-N/on-day-num format is preferred.
        try {
            return Integer.valueOf(key);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private RewardDefinition readDefinition(org.bukkit.configuration.ConfigurationSection root, String key) {
        RewardDefinition definition = new RewardDefinition();
        definition.priority = root.getInt(key + ".priority", key.equalsIgnoreCase("default") ? -1 : 0);
        var display = root.getConfigurationSection(key + ".display-item");
        if (display != null) {
            definition.material = material(display.getString("material", "chest"));
            definition.amount = definition.material == Material.PLAYER_HEAD ? 1 : display.getInt("amount", 1);
            definition.lore = display.getStringList("lore");
        }
        definition.sound = root.getString(key + ".redeem-sound", "");
        definition.category = root.getString(key + ".category", "");
        var rewards = root.getMapList(key + ".rewards");
        for (Map<?, ?> raw : rewards) {
            String type = String.valueOf(raw.get("type"));
            if (type.equalsIgnoreCase("item")) {
                int amount = raw.get("amount") instanceof Number number ? number.intValue() : 1;
                definition.rewards.add(new ItemStack(material(String.valueOf(raw.get("material"))), amount));
            } else if (type.equalsIgnoreCase("random") && raw.get("rewards") instanceof List<?> random) {
                // "random": exactly one of the nested rewards
                if (!random.isEmpty()) {
                    Object chosen = random.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(random.size()));
                    if (chosen instanceof Map<?, ?> entry && "item".equals(String.valueOf(entry.get("type")))) {
                        int amount = entry.get("amount") instanceof Number number ? number.intValue() : 1;
                        definition.rewards.add(new ItemStack(material(String.valueOf(entry.get("material"))), amount));
                    }
                }
            }
        }
        return definition;
    }

    private void copyInto(RewardDefinition from, RewardDefinition to) {
        to.material = from.material;
        to.amount = from.amount;
        to.priority = from.priority;
        to.category = from.category;
        to.lore = from.lore;
        to.sound = from.sound;
        to.rewards.clear();
        to.rewards.addAll(from.rewards);
    }

    private Material material(String raw) {
        try {
            return Material.valueOf(raw.toUpperCase(Locale.ROOT).replace("MINECRAFT:", ""));
        } catch (IllegalArgumentException e) {
            return Material.CHEST;
        }
    }

    /* ------------------------------------------------------------------ */
    /* data                                                               */
    /* ------------------------------------------------------------------ */

    private void loadData() {
        var section = storage.yaml().getConfigurationSection("users");
        if (section == null) {
            return;
        }
        for (String key : section.getKeys(false)) {
            if (!section.isConfigurationSection(key)) {
                // Do not turn a scalar/unreadable row into defaults and overwrite it
                // on the next save. The importer uses the same conservative rule.
                plugin.getLogger().warning("Rewards: preserving non-section user entry '" + key + "'");
                continue;
            }
            try {
                UUID id = UUID.fromString(key);
                PlayerData playerData = new PlayerData();
                playerData.day = storage.yaml().getInt("users." + key + ".day", 1);
                playerData.streak = storage.yaml().getInt("users." + key + ".streak", 0);
                playerData.lastClaim = storage.yaml().getLong("users." + key + ".last-claim", 0L);
                playerData.playtimeMinutesToday = storage.yaml().getLong("users." + key + ".playtime-today", 0L);
                playerData.playtimeTotalMinutes = storage.yaml().getLong("users." + key + ".playtime-total", 0L);
                playerData.dayStart = storage.yaml().getLong("users." + key + ".day-start", 0L);
                loadClaimedGoalCounts(playerData, key);
                data.put(id, playerData);
            } catch (RuntimeException e) {
                // A bad user row must not prevent the other rows from loading, but
                // corruption should not disappear without a diagnostic either.
                plugin.getLogger().warning("Rewards: skipping corrupted user entry '" + key
                        + "': " + e.getMessage());
            }
        }
    }

    private void loadClaimedGoalCounts(PlayerData playerData, String key) {
        String path = "users." + key;
        long legacyClaimed = storage.yaml().getLong(path + ".legacy-import.playtime-claimed", -1L);
        boolean legacyCurrent = storage.yaml().getBoolean(
                path + ".legacy-import.playtime-current", false);
        if (legacyCurrent) {
            if (legacyClaimed < 0 || legacyClaimed > playerData.playtimeMinutesToday) {
                // Do not load a half-migrated row: guessing here could pay old goals
                // twice. loadData() reports and preserves the original YAML instead.
                throw new IllegalArgumentException("invalid legacy playtime migration marker");
            }
            playerData.legacyClaimedPlaytime = legacyClaimed;
            playerData.legacyPlaytimeCurrent = true;
        } else if (storage.yaml().contains(path + ".legacy-import.playtime-current")) {
            playerData.legacyClaimedPlaytime = Math.max(0L, legacyClaimed);
        }

        var counts = storage.yaml().getConfigurationSection(path + ".claimed-goal-counts");
        if (counts != null) {
            for (String goalKey : counts.getKeys(false)) {
                try {
                    int goal = Integer.parseInt(goalKey);
                    long count = counts.getLong(goalKey, 0L);
                    if (goal >= 0 && count > 0) {
                        playerData.claimedGoalCounts.put(goal, count);
                    }
                } catch (NumberFormatException e) {
                    plugin.getLogger().warning("Rewards: ignoring invalid claimed-goal index '" + goalKey + "'");
                }
            }
            return;
        }
        if (legacyCurrent) {
            // LushRewards stored a global-minute timestamp, not goal indexes. Convert
            // it with the old module's availability rules before the first new tick.
            for (int i = 0; i < playtimeGoals.size(); i++) {
                TimedGoal goal = playtimeGoals.get(i);
                long count = legacyAmountAvailableAt(legacyClaimed, goal.minutes(),
                        goal.repeat(), goal.repeatsUntil());
                if (count > 0) {
                    playerData.claimedGoalCounts.put(i, count);
                }
            }
            return;
        }
        // The first port stored a set of goal indexes. Migrate that representation
        // once; the new map also retains repeated grants.
        for (int goal : storage.yaml().getIntegerList(path + ".claimed-goals")) {
            if (goal >= 0) {
                playerData.claimedGoalCounts.put(goal, 1L);
            }
        }
    }

    private void saveData() {
        data.forEach((id, playerData) -> {
            String path = "users." + id;
            storage.yaml().set(path + ".day", playerData.day);
            storage.yaml().set(path + ".streak", playerData.streak);
            storage.yaml().set(path + ".last-claim", playerData.lastClaim);
            storage.yaml().set(path + ".playtime-today", playerData.playtimeMinutesToday);
            storage.yaml().set(path + ".playtime-total", playerData.playtimeTotalMinutes);
            storage.yaml().set(path + ".day-start", playerData.dayStart);
            List<Integer> claimed = playerData.claimedGoalCounts.entrySet().stream()
                    .filter(entry -> entry.getValue() > 0)
                    .map(entry -> entry.getKey())
                    .sorted()
                    .toList();
            storage.yaml().set(path + ".claimed-goals", claimed);
            storage.yaml().set(path + ".claimed-goal-counts", new HashMap<>(playerData.claimedGoalCounts));
            if (storage.yaml().contains(path + ".legacy-import.playtime-current")) {
                // Keep the migration marker at the last actually granted playtime,
                // not at the current (possibly not yet claimed) playtime.
                storage.yaml().set(path + ".legacy-import.playtime-current",
                        playerData.legacyPlaytimeCurrent);
                storage.yaml().set(path + ".legacy-import.playtime-claimed",
                        Math.max(0L, playerData.legacyClaimedPlaytime));
            }
        });
        storage.save();
    }

    private PlayerData data(Player player) {
        return data.computeIfAbsent(player.getUniqueId(), k -> new PlayerData());
    }

    private boolean canClaimDaily(PlayerData playerData) {
        if (playerData.lastClaim == 0) {
            return true;
        }
        return !sameDay(playerData.lastClaim, System.currentTimeMillis());
    }

    private boolean sameDay(long first, long second) {
        java.time.LocalDate a = java.time.Instant.ofEpochMilli(first).atZone(java.time.ZoneId.systemDefault()).toLocalDate();
        java.time.LocalDate b = java.time.Instant.ofEpochMilli(second).atZone(java.time.ZoneId.systemDefault()).toLocalDate();
        return a.equals(b);
    }

    /* ------------------------------------------------------------------ */
    /* claiming                                                           */
    /* ------------------------------------------------------------------ */

    /** Reward-mode / stacking / upcoming live in daily-rewards.yml, not config.yml. */
    private String dailyString(String path, String def) {
        return dailyFile == null ? def : dailyFile.getString(path, def);
    }

    private boolean dailyBool(String path, boolean def) {
        return dailyFile == null ? def : dailyFile.getBoolean(path, def);
    }

    /** Every reward registered for a day (used when stacking is enabled). */
    private List<RewardDefinition> dailyRewardsForDay(int day) {
        List<RewardDefinition> out = new ArrayList<>();
        RewardDefinition exact = dailyRewards.get(day);
        if (exact != null) {
            out.add(exact);
        }
        out.add(defaultDaily);
        return out;
    }

    private RewardDefinition definitionForDay(int day) {
        RewardDefinition definition = dailyRewards.get(day);
        if (definition == null || defaultDaily.priority > definition.priority) {
            return defaultDaily;
        }
        return definition;
    }

    private void claimDaily(Player player) {
        PlayerData playerData = data(player);
        if (!canClaimDaily(playerData)) {
            player.sendMessage(msgComponent("already-claimed"));
            return;
        }
        long now = System.currentTimeMillis();
        // reward-mode: streak resets the ladder on a missed day, "static" keeps
        // the day the player reached so it never goes backwards.
        String rewardMode = dailyString("reward-mode", "streak").toLowerCase(java.util.Locale.ROOT);
        if (!rewardMode.equals("static") && playerData.lastClaim == 0 && playerData.streak > 0) {
            // The first LushRewards importer could store a streak without a claim
            // date. The old module treats that as a missed day on the next claim;
            // do not increment the stale streak as though yesterday was claimed.
            playerData.streak = 0;
        }
        boolean streakContinues = rewardMode.equals("static") || playerData.lastClaim != 0
                && java.time.Instant.ofEpochMilli(playerData.lastClaim).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
                .plusDays(1).equals(java.time.Instant.ofEpochMilli(now)
                        .atZone(java.time.ZoneId.systemDefault()).toLocalDate());
        if (playerData.lastClaim != 0 && !streakContinues) {
            playerData.day = 1;
            playerData.streak = 0;
        }
        // allow-reward-stacking: hand out every reward of the current day, not just
        // the highest-priority one. Without stacking only the day's reward is given.
        RewardDefinition definition = definitionForDay(playerData.day);
        if (dailyBool("allow-reward-stacking", false)) {
            for (RewardDefinition extra : dailyRewardsForDay(playerData.day)) {
                give(player, extra);
            }
        } else {
            give(player, definition);
        }
        playerData.lastClaim = now;
        playerData.streak++;
        int maxDay = dailyRewards.isEmpty() ? 1 : dailyRewards.keySet().stream().max(Integer::compareTo).orElse(1);
        playerData.day = playerData.day >= maxDay ? maxDay : playerData.day + 1;
        int resetAt = cfgInt("reset-days-at", -1);
        if (resetAt > 0 && playerData.day > resetAt) {
            playerData.day = 1;
        }
        saveData();
        player.sendMessage(msgComponent("daily-given",
                "day", String.valueOf(playerData.day - 1), "streak", String.valueOf(playerData.streak)));
        playSound(player, definition.sound.isBlank()
                ? cfgString("default-redeem-sound", "ENTITY_PLAYER_LEVELUP") : definition.sound);
    }

    private void give(Player player, RewardDefinition definition) {
        for (ItemStack item : definition.rewards) {
            Items.giveOrDrop(player, item.clone());
        }
    }

    private void playSound(Player player, String raw) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        try {
            player.playSound(player.getLocation(), org.bukkit.Sound.valueOf(raw.toUpperCase(Locale.ROOT)), 1f, 1f);
        } catch (IllegalArgumentException ignored) {
            // unknown sound
        }
    }

    private void tickPlaytime() {
        long now = System.currentTimeMillis();
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            PlayerData playerData = data(player);
            if (playerData.joinTime == 0) {
                playerData.joinTime = now;
            }
            long minutes = Math.max(0, (now - playerData.joinTime) / 60_000L);
            playerData.joinTime = now;
            // AFK time should not count towards playtime goals.
            if (cfgBool("playtime-ignore-afk", true)
                    && player.getIdleDuration().toMinutes() >= cfgInt("afk-threshold-minutes", 5)) {
                continue;
            }
            playerData.playtimeMinutesToday += minutes;
            playerData.playtimeTotalMinutes += minutes;
            boolean granted = false;
            for (int i = 0; i < playtimeGoals.size(); i++) {
                TimedGoal goal = playtimeGoals.get(i);
                long available = goal.amountAvailableAt(playerData.playtimeMinutesToday);
                long claimed = playerData.claimedGoalCounts.getOrDefault(i, 0L);
                if (available > claimed) {
                    long due = available - claimed;
                    for (long n = 0; n < due; n++) {
                        give(player, goal.definition());
                    }
                    playerData.claimedGoalCounts.put(i, available);
                    player.sendMessage(msgComponent("playtime-given", "minutes", String.valueOf(goal.minutes())));
                    granted = true;
                }
            }
            if (granted && playerData.legacyPlaytimeCurrent) {
                playerData.legacyClaimedPlaytime = playerData.playtimeMinutesToday;
            }
            resetPlaytimeIfNeeded(playerData, now);
        }
        saveData();
    }

    private void resetPlaytimeIfNeeded(PlayerData playerData, long now) {
        int resetDays = playtimeResetDays;
        if (playerData.dayStart == 0) {
            playerData.dayStart = now;
            return;
        }
        // Zero (and negative values) mean lifetime tracking in the original module.
        if (resetDays <= 0) {
            return;
        }
        long elapsedDays = (now - playerData.dayStart) / 86_400_000L;
        if (elapsedDays >= resetDays && !sameDay(playerData.dayStart, now)) {
            playerData.playtimeMinutesToday = 0;
            playerData.claimedGoalCounts.clear();
            playerData.dayStart = now;
            playerData.legacyPlaytimeCurrent = false;
            playerData.legacyClaimedPlaytime = 0L;
        }
    }

    private boolean hasClaimablePlaytime(PlayerData playerData) {
        for (int i = 0; i < playtimeGoals.size(); i++) {
            long available = playtimeGoals.get(i).amountAvailableAt(playerData.playtimeMinutesToday);
            if (available > playerData.claimedGoalCounts.getOrDefault(i, 0L)) {
                return true;
            }
        }
        return false;
    }

    private boolean shouldRemind(Player player) {
        PlayerData playerData = data(player);
        boolean daily = dailyBool("enable-notifications", true) && canClaimDaily(playerData);
        boolean playtime = playtimeNotifications && hasClaimablePlaytime(playerData);
        return daily || playtime;
    }

    private void sendReminder() {
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            if (shouldRemind(player)) {
                player.sendMessage(msgComponent("reminder"));
                playSound(player, cfgString("reminder-sound", "BLOCK_NOTE_BLOCK_PLING"));
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /* GUI                                                                */
    /* ------------------------------------------------------------------ */

    private void openGui(Player player) {
        PlayerData playerData = data(player);
        var categories = config().getConfigurationSection("categories");
        int size = 54;
        Inventory inventory = Bukkit.createInventory(null, size,
                Text.parse(cfgString("gui-title", "&8Daily Rewards")));
        ownView(plainTitleOf(cfgString("gui-title", "&8Daily Rewards")));
        int slot = 0;
        int maxDay = dailyRewards.isEmpty() ? 1 : dailyRewards.keySet().stream().max(Integer::compareTo).orElse(1);
        for (int day = 1; day <= maxDay && slot < 45; day++, slot++) {
            RewardDefinition definition = definitionForDay(day);
            boolean claimed = day < playerData.day || (!canClaimDaily(playerData) && day == playerData.day - 1);
            boolean current = day == playerData.day;
            // A reward's category provides the GUI icon; the display-item material wins
            // when the category is unknown, so old configs keep working.
            String upcoming = dailyString("upcoming-category", "large");
            boolean isUpcoming = !definition.category.isEmpty() && definition.category.equalsIgnoreCase(upcoming);
            Material icon = definition.category.isEmpty()
                    ? definition.material
                    : categoryMaterial(definition.category, definition.material);
            ItemStack item = new ItemStack(icon, Math.max(1, definition.amount));
            if (item.getItemMeta() != null) {
                ItemMeta meta = item.getItemMeta();
                meta.displayName(Text.parse((claimed ? "<green>" : current ? "<gold>" : "<gray>")
                        + "Day " + day + (playerData.streak > 0 ? " (streak " + playerData.streak + ")" : "")));
                List<Component> lore = new ArrayList<>();
                for (String line : definition.lore) {
                    lore.add(Text.parse(line));
                }
                lore.add(Text.parse(claimed ? "<green>Claimed" : current ? "<yellow>Click to claim" : "<dark_gray>Locked"));
                if (isUpcoming) {
                    lore.add(Text.parse("<light_purple>Upcoming category: " + definition.category));
                }
                meta.lore(lore);
                item.setItemMeta(meta);
            }
            inventory.setItem(slot, item);
        }
        ItemStack info = new ItemStack(Material.BOOK);
        if (info.getItemMeta() != null) {
            ItemMeta meta = info.getItemMeta();
            meta.displayName(Text.parse("<gold>Rewards"));
            meta.lore(List.of(
                    Text.parse("<gray>Day: <white>" + playerData.day),
                    Text.parse("<gray>Streak: <white>" + playerData.streak),
                    Text.parse("<gray>Playtime today: <white>" + playerData.playtimeMinutesToday + " min"),
                    Text.parse("<yellow>Click to claim!")));
            info.setItemMeta(meta);
        }
        inventory.setItem(49, info);
        openGuis.put(player.getUniqueId(), "main");
        player.openInventory(inventory);
    }

    /** Icon material for a reward day, from {@code categories.<tier>.material}. */
    private Material categoryMaterial(String tier, Material fallback) {
        var categories = config().getConfigurationSection("categories");
        if (categories == null || !categories.isConfigurationSection(tier)) {
            return fallback;
        }
        String name = categories.getString(tier + ".material");
        if (name == null) {
            return fallback;
        }
        Material material = Material.matchMaterial(name);
        return material == null ? fallback : material;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!openGuis.containsKey(player.getUniqueId())) {
            return;
        }
        // Cancel first: a shift-click or hotbar swap from the player's own inventory can
        // push real items into the reward display slots, which vanish on close.
        event.setCancelled(true);
        if (event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        claimDaily(player);
        player.closeInventory();
        openGuis.remove(player.getUniqueId());
    }

    /* ------------------------------------------------------------------ */
    /* events                                                             */
    /* ------------------------------------------------------------------ */

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        PlayerData playerData = data(event.getPlayer());
        playerData.joinTime = System.currentTimeMillis();
        if (playerData.dayStart == 0) {
            playerData.dayStart = System.currentTimeMillis();
        }
        if (shouldRemind(event.getPlayer())) {
            event.getPlayer().sendMessage(msgComponent("reminder"));
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        PlayerData playerData = data.computeIfAbsent(event.getPlayer().getUniqueId(), k -> new PlayerData());
        if (playerData.joinTime > 0) {
            long minutes = Math.max(0, (System.currentTimeMillis() - playerData.joinTime) / 60_000L);
            playerData.playtimeMinutesToday += minutes;
            playerData.playtimeTotalMinutes += minutes;
            playerData.joinTime = 0;
        }
        saveData();
    }

    /* ------------------------------------------------------------------ */
    /* command                                                            */
    /* ------------------------------------------------------------------ */

    private final class RewardsCommand implements org.bukkit.command.CommandExecutor, org.bukkit.command.TabCompleter {
        @Override
        public boolean onCommand(@NotNull org.bukkit.command.CommandSender sender,
                                 @NotNull org.bukkit.command.Command command,
                                 @NotNull String label, String @NotNull [] args) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(plugin.getLang().component("players-only"));
                return true;
            }
            String sub = args.length == 0 ? "gui" : args[0].toLowerCase(Locale.ROOT);
            switch (sub) {
                case "gui", "menu" -> {
                    if (!player.hasPermission("samplese.rewards")) {
                        player.sendMessage(plugin.getLang().component("no-permission"));
                        return true;
                    }
                    openGui(player);
                }
                case "claim" -> {
                    if (!player.hasPermission("samplese.rewards")) {
                        player.sendMessage(plugin.getLang().component("no-permission"));
                        return true;
                    }
                    claimDaily(player);
                }
                case "reload" -> {
                    if (!player.hasPermission("samplese.rewards.admin")) {
                        player.sendMessage(plugin.getLang().component("no-permission"));
                        return true;
                    }
                    reloadConfig();
                    loadDefinitions();
                    player.sendMessage(msgComponent("reloaded"));
                }
                case "edit-user" -> {
                    if (!player.hasPermission("samplese.rewards.admin")) {
                        player.sendMessage(plugin.getLang().component("no-permission"));
                        return true;
                    }
                    if (args.length < 4) {
                        player.sendMessage(msgComponent("edit-usage"));
                        return true;
                    }
                    var target = plugin.getServer().getPlayerExact(args[args.length - 1]);
                    if (target == null) {
                        player.sendMessage(msgComponent("unknown-player", "player", args[args.length - 1]));
                        return true;
                    }
                    PlayerData playerData = data(target);
                    switch (args[2].toLowerCase(Locale.ROOT)) {
                        case "reset" -> {
                            playerData.day = 1;
                            playerData.streak = 0;
                            playerData.lastClaim = 0;
                            saveData();
                            player.sendMessage(msgComponent("edit-reset", "player", target.getName()));
                        }
                        case "set-days" -> {
                            if (args.length < 5) {
                                player.sendMessage(msgComponent("edit-usage"));
                                return true;
                            }
                            try {
                                playerData.day = Integer.parseInt(args[3]);
                                saveData();
                                player.sendMessage(msgComponent("edit-set-days",
                                        "player", target.getName(), "day", String.valueOf(playerData.day)));
                            } catch (NumberFormatException e) {
                                player.sendMessage(msgComponent("edit-usage"));
                            }
                        }
                        case "set-streak" -> {
                            if (args.length < 5) {
                                player.sendMessage(msgComponent("edit-usage"));
                                return true;
                            }
                            try {
                                playerData.streak = Integer.parseInt(args[3]);
                                saveData();
                                player.sendMessage(msgComponent("edit-set-streak",
                                        "player", target.getName(), "streak", String.valueOf(playerData.streak)));
                            } catch (NumberFormatException e) {
                                player.sendMessage(msgComponent("edit-usage"));
                            }
                        }
                        default -> player.sendMessage(msgComponent("edit-usage"));
                    }
                }
                case "set-playtime" -> {
                    if (!player.hasPermission("samplese.rewards.admin")) {
                        player.sendMessage(plugin.getLang().component("no-permission"));
                        return true;
                    }
                    if (args.length < 3) {
                        player.sendMessage(msgComponent("set-playtime-usage"));
                        return true;
                    }
                    var target = plugin.getServer().getPlayerExact(args[2]);
                    if (target == null) {
                        player.sendMessage(msgComponent("unknown-player", "player", args[2]));
                        return true;
                    }
                    try {
                        PlayerData targetData = data(target);
                        targetData.playtimeMinutesToday = Long.parseLong(args[1]);
                        // A manual playtime edit takes over from the legacy marker;
                        // otherwise a later reload could reject the edited value.
                        targetData.legacyPlaytimeCurrent = false;
                        targetData.legacyClaimedPlaytime = 0L;
                        saveData();
                        player.sendMessage(msgComponent("playtime-set",
                                "player", target.getName(), "playtime", args[1]));
                    } catch (NumberFormatException e) {
                        player.sendMessage(msgComponent("set-playtime-usage"));
                    }
                }
                case "version" -> player.sendMessage(msgComponent("version",
                        "version", plugin.getPluginMeta().getVersion()));
                default -> {
                    if (args[0].equalsIgnoreCase("help")) {
                        player.sendMessage(msgComponent("help-header"));
                        player.sendMessage(msgComponent("help-open"));
                        player.sendMessage(msgComponent("help-claim"));
                        return true;
                    }
                    openGui(player);
                }
            }
            return true;
        }

        @Override
        public List<String> onTabComplete(@NotNull org.bukkit.command.CommandSender sender,
                                          @NotNull org.bukkit.command.Command command,
                                          @NotNull String alias, String @NotNull [] args) {
            if (args.length == 1) {
                return List.of("gui", "claim", "reload", "edit-user", "set-playtime", "version", "help")
                        .stream().filter(option -> option.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
            }
            if (args.length == 3 && args[0].equalsIgnoreCase("edit-user")) {
                return List.of("reset", "set-days", "set-streak");
            }
            if (args.length >= 3 && (args[0].equalsIgnoreCase("edit-user") || args[0].equalsIgnoreCase("set-playtime"))) {
                return plugin.getServer().getOnlinePlayers().stream().map(Player::getName).toList();
            }
            return List.of();
        }
    }

    /**
     * A drag never fires InventoryClickEvent, so cancelling clicks alone does not
     * protect a menu: dragging an item into the top inventory would move it. Every
     * GUI that cancels clicks needs this too.
     */
    @EventHandler
    public void onDrag(org.bukkit.event.inventory.InventoryDragEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!openGuis.containsKey(player.getUniqueId())) {
            return;
        }
        // Only a drag that reaches the menu matters; dragging inside the player's
        // own inventory must stay untouched.
        int topSize = event.getView().getTopInventory().getSize();
        for (int raw : event.getInventorySlots()) {
            if (raw < topSize) {
                event.setCancelled(true);
                return;
            }
        }
    }
}
