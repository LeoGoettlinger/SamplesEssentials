package su.samplecraft.essentials.migrate;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import su.samplecraft.essentials.SamplesEssentials;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

/**
 * One-shot importer for the old standalone plugins.
 * <p>
 * Reads the legacy data folders that shipped next to the jars and writes them
 * into the merged module formats. Everything is idempotent: an entry that already
 * exists in the new file is skipped, never duplicated, so the import can be run
 * again after a crash.
 * <p>
 * Supported sources (each detected by its folder name inside the plugins dir):
 * <ul>
 *   <li>{@code VRXClans} / {@code vrx-clans} - {@code Clans/database.db}
 *       (SQLite: {@code vrx_clans} + {@code vrx_members}) into
 *       {@code economy/clans/clans.yml}</li>
 *   <li>{@code InventorySave} - {@code <id>.yml} into
 *       {@code general/inventorysave/inventories/<id>.yml}</li>
 *   <li>{@code FancyNpcs} - {@code npcs.yml} into {@code gameplay/npcs/npcs.yml}
 *       (only if the target has no NPCs yet)</li>
 *   <li>{@code LushRewards} - {@code data.db} into
 *       {@code general/rewards/data/users.yml}, with the original module JSON archived</li>
 *   <li>{@code CrazyAuctions} - {@code data.yml} into
 *       {@code economy/auction/data/auctions.yml}</li>
 * </ul>
 * Other legacy folders either hold no player data (SetHomeGUI ships configs only,
 * Protect ships schematics only) or belong to a plugin that stays standalone
 * (GravesX uses an H2 database the module does not replace).
 */
public final class LegacyImporter {

    private final SamplesEssentials plugin;
    /** Larger legacy longs cannot be copied exactly into the module's double prices. */
    private static final long AUCTION_MAX_EXACT_PRICE = (1L << 53) - 1;

    public LegacyImporter(SamplesEssentials plugin) {
        this.plugin = plugin;
    }

    /** Result of one import source. */
    public record Report(String source, int imported, int skipped, List<String> notes) {
        public String summary() {
            StringBuilder sb = new StringBuilder(source).append(": ")
                    .append(imported).append(" imported, ")
                    .append(skipped).append(" skipped");
            if (!notes.isEmpty()) {
                sb.append(" (").append(String.join("; ", notes)).append(')');
            }
            return sb.toString();
        }
    }

    /** Runs every importer and returns one report per source that was found. */
    public List<Report> run() {
        List<Report> reports = new ArrayList<>();
        File plugins = pluginsFolder();
        if (plugins == null) {
            plugins = plugin.getDataFolder().getParentFile();
        }
        if (plugins == null) {
            return reports;
        }
        Report clans = importClans(plugins);
        if (clans != null) {
            reports.add(clans);
        }
        Report inventories = importInventories(plugins);
        if (inventories != null) {
            reports.add(inventories);
        }
        Report npcs = importNpcs(plugins);
        if (npcs != null) {
            reports.add(npcs);
        }
        Report hunt = importAdvancedHunt(plugins);
        if (hunt != null) {
            reports.add(hunt);
        }
        Report pvp = importPvp(plugins);
        if (pvp != null) {
            reports.add(pvp);
        }
        Report jobs = importJobs(plugins);
        if (jobs != null) {
            reports.add(jobs);
        }
        Report rewards = importRewards(plugins);
        if (rewards != null) {
            reports.add(rewards);
        }
        Report auction = importCrazyAuctions(plugins);
        if (auction != null) {
            reports.add(auction);
        }
        return reports;
    }

    private File pluginsFolder() {
        return plugin.getDataFolder().getParentFile();
    }

    private static File firstExisting(File base, String... names) {
        if (base == null) {
            return null;
        }
        for (String name : names) {
            File candidate = new File(base, name);
            if (candidate.isDirectory()) {
                return candidate;
            }
        }
        return null;
    }

    /* ------------------------------------------------------------------ */
    /* clans                                                              */
    /* ------------------------------------------------------------------ */

    private Report importClans(File plugins) {
        File legacy = firstExisting(plugins, "VRXClans", "vrx-clans", "VRXClans-1.0.4");
        if (legacy == null) {
            return null;
        }
        File database = new File(legacy, "Clans/database.db");
        if (!database.isFile()) {
            database = new File(legacy, "database.db");
        }
        File target = new File(plugin.getDataFolder(), "economy/clans/clans.yml");
        if (!database.isFile()) {
            return new Report("clans", 0, 0, List.of("no database.db in " + legacy.getName()));
        }
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            return new Report("clans", 0, 0, List.of("could not create " + parent));
        }
        YamlConfiguration yaml;
        try {
            yaml = loadYaml(target);
            if (yaml.contains("clans") && yaml.getConfigurationSection("clans") == null) {
                return new Report("clans", 0, 0, List.of("target clans is not a YAML section"));
            }
        } catch (Exception e) {
            return new Report("clans", 0, 0, List.of("target is unreadable: " + auctionReason(e)));
        }
        int imported = 0;
        int skipped = 0;
        List<String> notes = new ArrayList<>();
        Connection connection = null;
        try {
            connection = openSqlite(database, plugins);
            if (connection == null) {
                return new Report("clans", 0, 0,
                        List.of("no SQLite driver available - copy the data by hand"));
            }
            Map<String, List<String[]>> members = readMembers(connection);
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery("SELECT * FROM vrx_clans")) {
                ResultSetMetaData meta = rows.getMetaData();
                while (rows.next()) {
                    Map<String, String> row = new LinkedHashMap<>();
                    for (int i = 1; i <= meta.getColumnCount(); i++) {
                        row.put(meta.getColumnName(i), rows.getString(i));
                    }
                    String name = row.get("name");
                    if (name == null || name.isBlank()) {
                        continue;
                    }
                    String path = "clans." + name.toLowerCase(Locale.ROOT);
                    if (yaml.contains(path)) {
                        skipped++;
                        continue;
                    }
                    writeClan(yaml, path, name, row, members.getOrDefault(name, List.of()));
                    imported++;
                }
            }
            if (imported > 0) {
                yaml.save(target);
            }
        } catch (Exception e) {
            notes.add("error: " + e.getMessage());
        } finally {
            if (connection != null) {
                try {
                    connection.close();
                } catch (Exception ignored) {
                    // nothing left to do
                }
            }
        }
        return new Report("clans", imported, skipped, notes);
    }

    /**
     * Opens the legacy SQLite database. Bukkit does not guarantee a SQLite driver,
     * but the old clan jar shades one in, so that is used as a fallback.
     */
    /** Kept alive for the lifetime of the importer: the driver reads from its jar lazily. */
    private static URLClassLoader driverLoader;

    private Connection openSqlite(File database, File plugins) {
        String url = "jdbc:sqlite:" + database.getAbsolutePath();
        try {
            return DriverManager.getConnection(url);
        } catch (Exception first) {
            File[] jars = plugins.listFiles((dir, fileName) -> fileName.endsWith(".jar"));
            if (jars == null) {
                return null;
            }
            // the driver ships shaded inside a few of the old jars; try every jar
            // that is likely to carry one before giving up
            List<File> candidates = new ArrayList<>();
            for (File jar : jars) {
                String lower = jar.getName().toLowerCase(Locale.ROOT);
                if (lower.contains("clan") || lower.contains("shop") || lower.contains("orders")
                        || lower.contains("inventoryrestore")) {
                    candidates.add(jar);
                }
            }
            for (File jar : candidates) {
                try {
                    URLClassLoader loader = new URLClassLoader(
                            new URL[]{jar.toURI().toURL()}, getClass().getClassLoader());
                    Class<?> driverClass = Class.forName("org.sqlite.JDBC", true, loader);
                    Driver driver = (Driver) driverClass.getDeclaredConstructor().newInstance();
                    Connection connection = driver.connect(url, new Properties());
                    // the loader must stay open while the connection is used
                    driverLoader = loader;
                    return connection;
                } catch (Exception ignored) {
                    // try the next jar
                }
            }
            return null;
        }
    }

    private Map<String, List<String[]>> readMembers(Connection connection) throws Exception {
        Map<String, List<String[]>> members = new LinkedHashMap<>();
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT uuid, clan_name, rank FROM vrx_members")) {
            while (rows.next()) {
                members.computeIfAbsent(rows.getString("clan_name"), key -> new ArrayList<>())
                        .add(new String[]{rows.getString("uuid"), rows.getString("rank")});
            }
        }
        return members;
    }

    private void writeClan(YamlConfiguration yaml, String path, String name,
                           Map<String, String> row, List<String[]> members) {
        yaml.set(path + ".name", name);
        yaml.set(path + ".bank", num(row.get("bank")));
        yaml.set(path + ".level", Math.max(1, (int) num(row.get("level"))));
        yaml.set(path + ".xp", num(row.get("xp")));
        yaml.set(path + ".kills", (int) num(row.get("kills")));
        yaml.set(path + ".deaths", (int) num(row.get("deaths")));
        yaml.set(path + ".last-upkeep", (long) num(row.get("lastUpkeep")));
        yaml.set(path + ".motd", str(row.get("motd")) == null ? "" : str(row.get("motd")));
        List<String> allies = splitCsv(str(row.get("allies")));
        List<String> rivals = splitCsv(str(row.get("rivals")));
        if (!allies.isEmpty()) {
            yaml.set(path + ".allies", allies);
        }
        if (!rivals.isEmpty()) {
            yaml.set(path + ".rivals", rivals);
        }
        String world = str(row.get("bWorld"));
        if (world != null && !world.isBlank()) {
            yaml.set(path + ".base.world", world);
            yaml.set(path + ".base.x", num(row.get("bX")));
            yaml.set(path + ".base.y", num(row.get("bY")));
            yaml.set(path + ".base.z", num(row.get("bZ")));
            yaml.set(path + ".base.yaw", num(row.get("bYaw")));
        }
        String leader = null;
        for (String[] member : members) {
            String uuid = member[0];
            String rank = member[1];
            if (uuid == null || uuid.isBlank()) {
                continue;
            }
            String memberPath = path + ".members." + uuid;
            yaml.set(memberPath + ".rank", rank == null ? "MEMBER" : rank);
            yaml.set(memberPath + ".name", name(uuid));
            if ("LEADER".equalsIgnoreCase(rank)) {
                leader = uuid;
            }
        }
        if (leader != null) {
            yaml.set(path + ".leader", leader);
            yaml.set(path + ".leader-name", name(leader));
        } else if (!members.isEmpty() && members.get(0)[0] != null) {
            // no explicit leader row: promote the first member so the clan stays usable
            String fallback = (String) members.get(0)[0];
            yaml.set(path + ".leader", fallback);
            yaml.set(path + ".leader-name", name(fallback));
            yaml.set(path + ".members." + fallback + ".rank", "LEADER");
        }
    }

    private String name(String uuid) {
        try {
            String resolved = plugin.getServer().getOfflinePlayer(UUID.fromString(uuid)).getName();
            return resolved == null ? uuid : resolved;
        } catch (IllegalArgumentException e) {
            return uuid;
        }
    }

    private static List<String> splitCsv(String raw) {
        List<String> result = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            return result;
        }
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                result.add(trimmed.toLowerCase(Locale.ROOT));
            }
        }
        return result;
    }

    /* ------------------------------------------------------------------ */
    /* inventories                                                        */
    /* ------------------------------------------------------------------ */

    private Report importInventories(File plugins) {
        File legacy = firstExisting(plugins, "InventorySave");
        if (legacy == null) {
            return null;
        }
        File[] files = legacy.listFiles((dir, fileName) -> fileName.endsWith(".yml"));
        if (files == null || files.length == 0) {
            return new Report("inventorysave", 0, 0, List.of("no saved inventories found"));
        }
        File targetFolder = new File(plugin.getDataFolder(), "general/inventorysave/inventories");
        if (!targetFolder.isDirectory() && !targetFolder.mkdirs()) {
            return new Report("inventorysave", 0, 0, List.of("could not create " + targetFolder));
        }
        int imported = 0;
        int skipped = 0;
        List<String> notes = new ArrayList<>();
        for (File source : files) {
            String id = source.getName().replace(".yml", "");
            File target = new File(targetFolder, id.toLowerCase(Locale.ROOT) + ".yml");
            if (target.exists()) {
                skipped++;
                if (!target.isFile()) {
                    notes.add(id + ": target is not a regular file");
                }
                continue;
            }
            try {
                YamlConfiguration old = loadYaml(source);
                if (old.getKeys(false).isEmpty()) {
                    throw new IllegalArgumentException("empty inventory source");
                }
                YamlConfiguration converted = new YamlConfiguration();
                ConfigurationSection inventory = old.getConfigurationSection("inventory");
                if (old.contains("inventory") && inventory == null) {
                    throw new IllegalArgumentException("inventory is not a YAML section");
                }
                if (inventory == null) {
                    // already in the new flat layout
                    converted = old;
                } else {
                    // The old plugin stored PlayerInventory#getContents(): the 36 main
                    // slots followed by the four armour slots and the offhand slot.
                    // The merged module keeps them separate, so split the tail off.
                    List<?> contents = orEmpty(inventory.getList("contents"));
                    List<?> main = contents.size() > 36 ? contents.subList(0, 36) : contents;
                    List<?> armors = orEmpty(inventory.getList("armors"));
                    if (armors.isEmpty() && contents.size() >= 40) {
                        armors = new ArrayList<>(contents.subList(36, 40));
                    }
                    List<?> extras = orEmpty(inventory.getList("extras"));
                    if (extras.isEmpty() && contents.size() >= 41) {
                        extras = java.util.Collections.singletonList(contents.get(40));
                    }
                    converted.set("contents", main);
                    converted.set("armor", armors);
                    converted.set("extra", extras);
                }
                converted.save(target);
                imported++;
            } catch (Exception e) {
                notes.add(id + ": " + e.getMessage());
            }
        }
        return new Report("inventorysave", imported, skipped, notes);
    }

    /* ------------------------------------------------------------------ */
    /* advancedhunt                                                       */
    /* ------------------------------------------------------------------ */

    private Report importAdvancedHunt(File plugins) {
        File legacy = firstExisting(plugins, "AdvancedHunt");
        if (legacy == null) {
            return null;
        }
        File database = new File(legacy, "database.db");
        if (!database.isFile()) {
            return new Report("advancedhunt", 0, 0, List.of("no database.db found"));
        }
        File collectionsFile = new File(plugin.getDataFolder(), "world/advancedhunt/collections.yml");
        File playersFile = new File(plugin.getDataFolder(), "world/advancedhunt/players.yml");
        File parent = collectionsFile.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            return new Report("advancedhunt", 0, 0, List.of("could not create " + parent));
        }
        YamlConfiguration collections;
        YamlConfiguration players;
        try {
            collections = loadYaml(collectionsFile);
            players = loadYaml(playersFile);
            if ((collections.contains("collections") && collections.getConfigurationSection("collections") == null)
                    || (players.contains("found") && players.getConfigurationSection("found") == null)) {
                return new Report("advancedhunt", 0, 0,
                        List.of("target collections/found is not a YAML section"));
            }
        } catch (Exception e) {
            return new Report("advancedhunt", 0, 0,
                    List.of("target is unreadable: " + auctionReason(e)));
        }
        int imported = 0;
        int skipped = 0;
        List<String> notes = new ArrayList<>();
        boolean collectionsChanged = false;
        boolean playersChanged = false;
        Connection connection = null;
        try {
            connection = openSqlite(database, plugins);
            if (connection == null) {
                return new Report("advancedhunt", 0, 0,
                        List.of("no SQLite driver available - copy the data by hand"));
            }
            // collection id -> collection name, and the collection settings
            Map<String, String> collectionNames = new LinkedHashMap<>();
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery(
                         "SELECT id, name, enabled, single_player_find, hide_after_found, rewards "
                                 + "FROM ah_collections")) {
                while (rows.next()) {
                    String name = rows.getString("name");
                    collectionNames.put(rows.getString("id"), name);
                    String collectionPath = "collections." + name.toLowerCase(Locale.ROOT);
                    String base = collectionPath + ".";
                    if (!collections.contains(collectionPath)) {
                        collections.set(base + "name", name);
                        collections.set(base + "enabled", rows.getInt("enabled") != 0);
                        collections.set(base + "single-player-find", rows.getInt("single_player_find") != 0);
                        collections.set(base + "hide-after-found", rows.getInt("hide_after_found") != 0);
                        writeRewards(collections, base + "rewards.", rows.getString("rewards"));
                        collectionsChanged = true;
                    }
                }
            }
            Map<String, String> treasureCollection = new LinkedHashMap<>();
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery(
                         "SELECT id, collection_id, world, x, y, z, material FROM ah_treasures")) {
                while (rows.next()) {
                    String collectionId = rows.getString("collection_id");
                    String collectionName = collectionNames.get(collectionId);
                    if (collectionName == null) {
                        skipped++;
                        continue;
                    }
                    String collectionPath = "collections." + collectionName.toLowerCase(Locale.ROOT);
                    if (nonSection(collections, collectionPath)
                            || nonSection(collections, collectionPath + ".treasures")) {
                        skipped++;
                        notes.add("advancedhunt " + collectionPath + ": existing collection is not a YAML section");
                        continue;
                    }
                    String base = collectionPath + ".treasures." + rows.getString("world") + "_"
                            + rows.getInt("x") + "_" + rows.getInt("y") + "_" + rows.getInt("z") + ".";
                    if (collections.contains(base.substring(0, base.length() - 1))) {
                        skipped++;
                        treasureCollection.put(rows.getString("id"), collectionName);
                        continue;
                    }
                    collections.set(base + "world", rows.getString("world"));
                    collections.set(base + "x", rows.getInt("x"));
                    collections.set(base + "y", rows.getInt("y"));
                    collections.set(base + "z", rows.getInt("z"));
                    collections.set(base + "material", rows.getString("material"));
                    treasureCollection.put(rows.getString("id"), collectionName);
                    imported++;
                    collectionsChanged = true;
                }
            }
            // per-player progress: found.<collection>.<uuid> = [treasure, ...]
            // the module stores the treasure key (world_x_y_z), so the old
            // treasure ids are translated through the coordinate key
            Map<String, String> treasureKeys = new LinkedHashMap<>();
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery(
                         "SELECT id, world, x, y, z FROM ah_treasures")) {
                while (rows.next()) {
                    treasureKeys.put(rows.getString("id"),
                            rows.getString("world") + "_" + rows.getInt("x")
                                    + "_" + rows.getInt("y") + "_" + rows.getInt("z"));
                }
            }
            int progress = 0;
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery(
                         "SELECT player_uuid, treasure_id FROM ah_player_found")) {
                while (rows.next()) {
                    String collectionName = treasureCollection.get(rows.getString("treasure_id"));
                    String treasureKey = treasureKeys.get(rows.getString("treasure_id"));
                    if (collectionName == null || treasureKey == null) {
                        continue;
                    }
                    String collectionPath = "found." + collectionName.toLowerCase(Locale.ROOT);
                    if (nonSection(players, collectionPath)) {
                        skipped++;
                        notes.add("advancedhunt " + collectionPath + ": existing collection is not a YAML section");
                        continue;
                    }
                    String path = collectionPath + "." + rows.getString("player_uuid");
                    Object existing = players.get(path);
                    if (existing != null && !(existing instanceof List<?>)) {
                        skipped++;
                        notes.add("advancedhunt " + path + ": existing progress is not a string list");
                        continue;
                    }
                    List<String> keys = new ArrayList<>();
                    if (existing instanceof List<?> list) {
                        boolean valid = true;
                        for (Object value : list) {
                            if (!(value instanceof String encoded)) {
                                valid = false;
                                break;
                            }
                            keys.add(encoded);
                        }
                        if (!valid) {
                            skipped++;
                            notes.add("advancedhunt " + path + ": existing progress is not a string list");
                            continue;
                        }
                    }
                    if (!keys.contains(treasureKey)) {
                        keys.add(treasureKey);
                        players.set(path, keys);
                        playersChanged = true;
                        progress++;
                    }
                }
            }
            if (collectionsChanged) {
                collections.save(collectionsFile);
            }
            if (playersChanged) {
                players.save(playersFile);
            }
            if (progress > 0) {
                notes.add(progress + " found entries");
            }
        } catch (Exception e) {
            notes.add("error: " + e.getMessage());
        } finally {
            if (connection != null) {
                try {
                    connection.close();
                } catch (Exception ignored) {
                    // nothing left to do
                }
            }
        }
        return new Report("advancedhunt", imported, skipped, notes);
    }

    /**
     * Converts the old JSON reward list into the module's
     * {@code rewards.commands} / {@code rewards.messages} lists. The old data used
     * {@code cheatcoins add}, the currency plugin only understands {@code give},
     * so that command is rewritten instead of silently failing at runtime.
     */
    private void writeRewards(YamlConfiguration yaml, String path, String json) {
        if (json == null || json.isBlank()) {
            return;
        }
        List<String> commands = new ArrayList<>();
        List<String> messages = new ArrayList<>();
        // the value never contains an unescaped comma, so splitting on the object
        // separator is safe for the two-element objects the old plugin wrote
        for (String chunk : json.split("\\}\\s*,\\s*\\{")) {
            String type = valueOf(chunk, "type");
            String value = valueOf(chunk, "value");
            if (type == null || value == null) {
                continue;
            }
            if ("COMMAND".equalsIgnoreCase(type)) {
                commands.add(value.replace("cheatcoins add ", "cheatcoins give "));
            } else {
                messages.add(value);
            }
        }
        if (!commands.isEmpty()) {
            yaml.set(path + "commands", commands);
        }
        if (!messages.isEmpty()) {
            yaml.set(path + "messages", messages);
        }
    }

    /** Minimal extractor for a {@code "key":"value"} pair in the old reward JSON. */
    private static String valueOf(String json, String key) {
        String marker = "\"" + key + "\":\"";
        int start = json.indexOf(marker);
        if (start < 0) {
            return null;
        }
        start += marker.length();
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '\\' && i + 1 < json.length()) {
                char next = json.charAt(++i);
                if (next == 'u' && i + 4 < json.length()) {
                    try {
                        sb.append((char) Integer.parseInt(json.substring(i + 1, i + 5), 16));
                        i += 4;
                        continue;
                    } catch (NumberFormatException ignored) {
                        // fall through and keep the literal escape
                    }
                }
                sb.append(next);
            } else if (c == '"') {
                break;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /* ------------------------------------------------------------------ */
    /* pvp                                                                */
    /* ------------------------------------------------------------------ */

    private Report importPvp(File plugins) {
        File legacy = firstExisting(plugins, "PvPManager");
        if (legacy == null) {
            return null;
        }
        File database = new File(legacy, "database.db");
        if (!database.isFile()) {
            return new Report("pvp", 0, 0, List.of("no database.db found"));
        }
        File target = new File(plugin.getDataFolder(), "moderation/pvp/data/players.yml");
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            return new Report("pvp", 0, 0, List.of("could not create " + parent));
        }
        YamlConfiguration yaml;
        try {
            yaml = loadYaml(target);
            if (yaml.contains("players") && yaml.getConfigurationSection("players") == null) {
                return new Report("pvp", 0, 0, List.of("target players is not a YAML section"));
            }
        } catch (Exception e) {
            return new Report("pvp", 0, 0, List.of("target is unreadable: " + auctionReason(e)));
        }
        int imported = 0;
        int skipped = 0;
        List<String> notes = new ArrayList<>();
        Connection connection = null;
        try {
            connection = openSqlite(database, plugins);
            if (connection == null) {
                return new Report("pvp", 0, 0,
                        List.of("no SQLite driver available - copy the data by hand"));
            }
            long now = System.currentTimeMillis();
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery(
                         "SELECT uuid, name, pvpstatus, newbie, newbie_timeleft FROM pmr_users")) {
                while (rows.next()) {
                    String uuid = rows.getString("uuid");
                    if (uuid == null || uuid.isBlank()) {
                        continue;
                    }
                    String path = "players." + uuid;
                    if (yaml.contains(path)) {
                        skipped++;
                        continue;
                    }
                    yaml.set(path + ".name", rows.getString("name"));
                    // pvpstatus 1 means PvP is on, which is the module default
                    if (rows.getInt("pvpstatus") == 0) {
                        yaml.set(path + ".pvp", false);
                    }
                    if (rows.getInt("newbie") != 0) {
                        long left = rows.getLong("newbie_timeleft");
                        if (left > 0) {
                            yaml.set(path + ".newbie-until", now + left * 1000L);
                        }
                    }
                    imported++;
                }
            }
            if (imported > 0) {
                yaml.save(target);
            }
        } catch (Exception e) {
            notes.add("error: " + e.getMessage());
        } finally {
            if (connection != null) {
                try {
                    connection.close();
                } catch (Exception ignored) {
                    // nothing left to do
                }
            }
        }
        return new Report("pvp", imported, skipped, notes);
    }

    /* ------------------------------------------------------------------ */
    /* jobs                                                               */
    /* ------------------------------------------------------------------ */

    private Report importJobs(File plugins) {
        File legacy = firstExisting(plugins, "UJobs");
        if (legacy == null) {
            return null;
        }
        File database = new File(legacy, "storage/ujobs.db");
        if (!database.isFile()) {
            database = new File(legacy, "ujobs.db");
        }
        if (!database.isFile()) {
            return new Report("jobs", 0, 0, List.of("no ujobs.db found"));
        }
        File target = new File(plugin.getDataFolder(), "economy/jobs/data/jobs.yml");
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            return new Report("jobs", 0, 0, List.of("could not create " + parent));
        }
        YamlConfiguration yaml;
        try {
            yaml = loadYaml(target);
        } catch (Exception e) {
            return new Report("jobs", 0, 0, List.of("target is unreadable: " + auctionReason(e)));
        }
        int imported = 0;
        int skipped = 0;
        List<String> notes = new ArrayList<>();
        Connection connection = null;
        try {
            connection = openSqlite(database, plugins);
            if (connection == null) {
                return new Report("jobs", 0, 0,
                        List.of("no SQLite driver available - copy the data by hand"));
            }
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery(
                         "SELECT uuid, job_id, job_level, job_exp FROM ujobs_player_jobs")) {
                while (rows.next()) {
                    String uuid = rows.getString("uuid");
                    String job = rows.getString("job_id");
                    if (uuid == null || job == null) {
                        continue;
                    }
                    if (nonSection(yaml, uuid)) {
                        skipped++;
                        notes.add("jobs " + uuid + ": existing player entry is not a YAML section");
                        continue;
                    }
                    String path = uuid + "." + job;
                    if (yaml.contains(path)) {
                        skipped++;
                        continue;
                    }
                    double exp = rows.getDouble("job_exp");
                    if (!Double.isFinite(exp) || exp < 0) {
                        skipped++;
                        continue;
                    }
                    yaml.set(path + ".level", Math.max(1, rows.getInt("job_level")));
                    yaml.set(path + ".exp", exp);
                    imported++;
                }
            }
            if (imported > 0) {
                yaml.save(target);
            }
        } catch (Exception e) {
            notes.add("error: " + e.getMessage());
        } finally {
            if (connection != null) {
                try {
                    connection.close();
                } catch (Exception ignored) {
                    // nothing left to do
                }
            }
        }
        return new Report("jobs", imported, skipped, notes);
    }

    /* ------------------------------------------------------------------ */
    /* crazy auctions                                                     */
    /* ------------------------------------------------------------------ */

    private Report importCrazyAuctions(File plugins) {
        File legacy = firstExisting(plugins, "CrazyAuctions", "CrazyAuctions-1.7.0");
        if (legacy == null) {
            return null;
        }
        File sourceFile = new File(legacy, "data.yml");
        if (!sourceFile.isFile()) {
            return new Report("crazyauctions", 0, 0, List.of("no data.yml found"));
        }
        File target = new File(plugin.getDataFolder(), "economy/auction/data/auctions.yml");
        YamlConfiguration source = new YamlConfiguration();
        YamlConfiguration targetYaml = new YamlConfiguration();
        try {
            // Do not let loadConfiguration() turn malformed input into an empty
            // tree and then overwrite the only readable copy on save.
            source.load(sourceFile);
            if (target.exists()) {
                targetYaml.load(target);
            }
        } catch (Exception e) {
            return new Report("crazyauctions", 0, 0,
                    List.of("unreadable YAML: " + auctionReason(e)));
        }
        Report report = convertCrazyAuctions(source, targetYaml, System.currentTimeMillis());
        if (report.imported() > 0) {
            try {
                File parent = target.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                    throw new IllegalStateException("could not create " + parent);
                }
                targetYaml.save(target);
            } catch (Exception e) {
                List<String> notes = new ArrayList<>(report.notes());
                notes.add("save error: " + auctionReason(e));
                return new Report("crazyauctions", report.imported(), report.skipped(), notes);
            }
        }
        return report;
    }

    /** Server-independent CrazyAuctions conversion, also used by synthetic fixtures. */
    static Report convertCrazyAuctions(YamlConfiguration source, YamlConfiguration targetYaml,
                                       long now) {
        int imported = 0;
        int skipped = 0;
        List<String> notes = new ArrayList<>();
        if ((targetYaml.contains("items") && targetYaml.getConfigurationSection("items") == null)
                || (targetYaml.contains("expired") && targetYaml.getConfigurationSection("expired") == null)
                || (targetYaml.contains("legacy-import")
                && targetYaml.getConfigurationSection("legacy-import") == null)
                || (targetYaml.contains("legacy-import.crazyauctions")
                && targetYaml.getConfigurationSection("legacy-import.crazyauctions") == null)
                || nonSection(targetYaml, "legacy-import.crazyauctions.items")
                || nonSection(targetYaml, "legacy-import.crazyauctions.expired")
                || nonSection(targetYaml, "legacy-import.crazyauctions.metadata")
                || nonSection(targetYaml, "legacy-import.crazyauctions.metadata.items")
                || nonSection(targetYaml, "legacy-import.crazyauctions.metadata.expired")) {
            return new Report("crazyauctions", 0, 0,
                    List.of("target auction data is not a YAML section"));
        }
        try {
            ConfigurationSection items = source.getConfigurationSection("Items");
            if (source.contains("Items") && items == null) {
                notes.add("Items is not a YAML section");
            } else if (items != null) {
                for (String key : items.getKeys(false)) {
                    try {
                        if (!validAuctionKey(key)) {
                            throw new IllegalArgumentException("invalid legacy id");
                        }
                        String marker = "legacy-import.crazyauctions.items." + key;
                        UUID id = auctionId(key);
                        if (targetYaml.contains(marker) || targetYaml.contains("items." + id)
                                || targetYaml.contains("items." + key)) {
                            skipped++;
                            continue;
                        }
                        String path = "Items." + key;
                        Long price = exactLong(source.get(path + ".Price"));
                        Long expires = exactLong(source.get(path + ".Time-Till-Expire"));
                        if (price == null || price <= 0 || price > AUCTION_MAX_EXACT_PRICE) {
                            throw new IllegalArgumentException("invalid or unsafe price");
                        }
                        if (expires == null || expires < 0) {
                            throw new IllegalArgumentException("invalid expiry timestamp");
                        }
                        Object biddableValue = source.get(path + ".Biddable");
                        if (!(biddableValue instanceof Boolean)) {
                            throw new IllegalArgumentException("Biddable is not a boolean");
                        }
                        boolean bidding = (Boolean) biddableValue;
                        UUID seller = auctionUuid(source.getString(path + ".Seller"));
                        if (seller == null) {
                            throw new IllegalArgumentException("Seller is not a UUID");
                        }
                        String encoded = auctionItem(source, path + ".Item");
                        String topBidder = source.getString(path + ".TopBidder");
                        boolean hasBidder = topBidder != null && !topBidder.isBlank()
                                && !topBidder.equalsIgnoreCase("None");
                        UUID bidder = null;
                        if (hasBidder) {
                            bidder = auctionUuid(topBidder);
                            if (bidder == null) {
                                throw new IllegalArgumentException("TopBidder is not a UUID");
                            }
                        }
                        if (!bidding && hasBidder) {
                            throw new IllegalArgumentException("sell listing has a bidder");
                        }
                        archiveAuctionMetadata(source, targetYaml, path,
                                "legacy-import.crazyauctions.metadata.items." + key, notes,
                                "Price", "Time-Till-Expire", "Biddable", "Seller", "SellerName",
                                "Item", "TopBidder", "TopBidderName");
                        long highestBid = bidding && hasBidder ? price : 0;
                        String targetPath = "items." + id;
                        targetYaml.set(targetPath + ".type", bidding ? "BID" : "SELL");
                        targetYaml.set(targetPath + ".seller", seller.toString());
                        targetYaml.set(targetPath + ".seller-name", source.getString(path + ".SellerName", "?"));
                        targetYaml.set(targetPath + ".item", encoded);
                        targetYaml.set(targetPath + ".price", (double) price);
                        targetYaml.set(targetPath + ".highest-bidder", bidder == null ? null : bidder.toString());
                        targetYaml.set(targetPath + ".highest-bidder-name", bidder == null ? null
                                : source.getString(path + ".TopBidderName", "?"));
                        targetYaml.set(targetPath + ".highest-bid", (double) highestBid);
                        // The legacy format has no listed-at field. Import time is a
                        // safe ordering value and never moves an expiry into the future.
                        targetYaml.set(targetPath + ".listed", Math.min(now, expires));
                        targetYaml.set(targetPath + ".expires", expires);
                        targetYaml.set(targetPath + ".claim-deadline", 0L);
                        targetYaml.set(marker, id.toString());
                        imported++;
                    } catch (Exception e) {
                        skipped++;
                        notes.add("Items." + key + ": " + auctionReason(e));
                    }
                }
            }

            ConfigurationSection expired = source.getConfigurationSection("OutOfTime/Cancelled");
            if (source.contains("OutOfTime/Cancelled") && expired == null) {
                notes.add("OutOfTime/Cancelled is not a YAML section");
            } else if (expired != null) {
                for (String key : expired.getKeys(false)) {
                    try {
                        if (!validAuctionKey(key)) {
                            throw new IllegalArgumentException("invalid legacy id");
                        }
                        String marker = "legacy-import.crazyauctions.expired." + key;
                        if (targetYaml.contains(marker)) {
                            skipped++;
                            continue;
                        }
                        String path = "OutOfTime/Cancelled." + key;
                        UUID owner = auctionUuid(source.getString(path + ".Seller"));
                        if (owner == null) {
                            throw new IllegalArgumentException("Seller is not a UUID");
                        }
                        String encoded = auctionItem(source, path + ".Item");
                        String ownerPath = "expired." + owner;
                        Object existing = targetYaml.get(ownerPath);
                        List<String> values = new ArrayList<>();
                        if (existing != null) {
                            if (!(existing instanceof List<?> list)) {
                                throw new IllegalArgumentException("target expired entry is not a list");
                            }
                            for (Object value : list) {
                                if (!(value instanceof String encodedItem)) {
                                    throw new IllegalArgumentException("target expired entry contains non-string data");
                                }
                                values.add(encodedItem);
                            }
                        }
                        archiveAuctionMetadata(source, targetYaml, path,
                                "legacy-import.crazyauctions.metadata.expired." + key, notes,
                                "Seller", "Item");
                        values.add(encoded);
                        targetYaml.set(ownerPath, values);
                        targetYaml.set(marker, owner.toString());
                        imported++;
                    } catch (Exception e) {
                        skipped++;
                        notes.add("OutOfTime/Cancelled." + key + ": " + auctionReason(e));
                    }
                }
            }
        } catch (Exception e) {
            notes.add("error: " + auctionReason(e));
        }
        return new Report("crazyauctions", imported, skipped, notes);
    }

    /* ------------------------------------------------------------------ */
    /* rewards                                                            */
    /* ------------------------------------------------------------------ */

    private Report importRewards(File plugins) {
        File legacy = firstExisting(plugins, "LushRewards");
        if (legacy == null) {
            return null;
        }
        File database = new File(legacy, "data.db");
        if (!database.isFile()) {
            return new Report("rewards", 0, 0, List.of("no data.db found"));
        }
        File target = new File(plugin.getDataFolder(), "general/rewards/data/users.yml");
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            return new Report("rewards", 0, 0, List.of("could not create " + parent));
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            // loadConfiguration() would turn an unreadable file into an empty
            // configuration and a later save could overwrite the only copy.
            if (target.exists()) {
                yaml.load(target);
            }
        } catch (Exception e) {
            return new Report("rewards", 0, 0,
                    List.of("target is unreadable: " + auctionReason(e)));
        }
        if ((yaml.contains("users") && yaml.getConfigurationSection("users") == null)
                || (yaml.contains("legacy-import")
                && yaml.getConfigurationSection("legacy-import") == null)
                || (yaml.contains("legacy-import.lushrewards")
                && yaml.getConfigurationSection("legacy-import.lushrewards") == null)) {
            return new Report("rewards", 0, 0,
                    List.of("target users/legacy-import is not a YAML section"));
        }
        int imported = 0;
        int skipped = 0;
        List<String> notes = new ArrayList<>();
        Connection connection = null;
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        try {
            connection = openSqlite(database, plugins);
            if (connection == null) {
                return new Report("rewards", 0, 0,
                        List.of("no SQLite driver available - copy the data by hand"));
            }
            Map<String, String> dailyJson = new LinkedHashMap<>();
            Map<String, String> dailyPlaytimeJson = new LinkedHashMap<>();
            Map<String, String> globalPlaytimeJson = new LinkedHashMap<>();
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery(
                         "SELECT uuid, \"daily-playtime-rewards_data\", \"global-playtime-rewards_data\", "
                                 + "\"daily-rewards_data\" FROM lushrewards_users_modules")) {
                while (rows.next()) {
                    String uuid = rewardUuid(rows.getString("uuid"));
                    if (uuid == null) {
                        notes.add("rewards: invalid uuid in lushrewards_users_modules");
                        continue;
                    }
                    dailyPlaytimeJson.put(uuid, rows.getString(2));
                    globalPlaytimeJson.put(uuid, rows.getString(3));
                    dailyJson.put(uuid, rows.getString(4));
                }
            }
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery(
                         "SELECT uuid, `data` FROM lushrewards_users")) {
                while (rows.next()) {
                    String uuid = rewardUuid(rows.getString("uuid"));
                    if (uuid == null) {
                        skipped++;
                        notes.add("rewards: invalid or missing user uuid");
                        continue;
                    }
                    String path = "users." + uuid;
                    String archive = "legacy-import.lushrewards." + uuid;
                    // contains(), rather than getConfigurationSection(), also
                    // protects a scalar or otherwise unreadable existing entry.
                    if (yaml.contains(path)) {
                        skipped++;
                        continue;
                    }
                    if (yaml.contains(archive)) {
                        skipped++;
                        notes.add("rewards " + uuid + ": previous import archive already exists");
                        continue;
                    }
                    try {
                        String totalJson = rows.getString(2);
                        Map<String, Object> values = rewardUserValues(totalJson,
                                dailyPlaytimeJson.get(uuid), globalPlaytimeJson.get(uuid),
                                dailyJson.get(uuid), today, zone);
                        // Nothing is written until every source field has passed
                        // validation. A bad row therefore cannot be half imported.
                        for (Map.Entry<String, Object> entry : values.entrySet()) {
                            yaml.set(path + "." + entry.getKey(), entry.getValue());
                        }
                        archiveRewardJson(yaml, archive, "user", totalJson);
                        archiveRewardJson(yaml, archive, "daily-playtime",
                                dailyPlaytimeJson.get(uuid));
                        archiveRewardJson(yaml, archive, "global-playtime",
                                globalPlaytimeJson.get(uuid));
                        archiveRewardJson(yaml, archive, "daily-rewards", dailyJson.get(uuid));
                        yaml.set(archive + ".imported", true);
                        imported++;
                    } catch (Exception e) {
                        skipped++;
                        notes.add("rewards " + uuid + ": " + auctionReason(e));
                    }
                }
            }
            if (imported > 0) {
                yaml.save(target);
            }
        } catch (Exception e) {
            notes.add("error: " + e.getMessage());
        } finally {
            if (connection != null) {
                try {
                    connection.close();
                } catch (Exception ignored) {
                    // nothing left to do
                }
            }
        }
        return new Report("rewards", imported, skipped, notes);
    }

    /* ------------------------------------------------------------------ */
    /* npcs                                                               */
    /* ------------------------------------------------------------------ */

    private Report importNpcs(File plugins) {
        File legacy = firstExisting(plugins, "FancyNpcs");
        if (legacy == null) {
            return null;
        }
        File source = new File(legacy, "npcs.yml");
        if (!source.isFile()) {
            return new Report("npcs", 0, 0, List.of("no npcs.yml found"));
        }
        File target = new File(plugin.getDataFolder(), "gameplay/npcs/npcs.yml");
        YamlConfiguration existing;
        try {
            existing = loadYaml(target);
        } catch (Exception e) {
            return new Report("npcs", 0, 0, List.of("target is unreadable: " + auctionReason(e)));
        }
        ConfigurationSection present = existing.getConfigurationSection("npcs");
        if (existing.contains("npcs") && present == null) {
            return new Report("npcs", 0, 0, List.of("target npcs is not a YAML section"));
        }
        if (present != null && !present.getKeys(false).isEmpty()) {
            // never overwrite a live NPC set; the module already migrated on enable
            return new Report("npcs", 0, present.getKeys(false).size(),
                    List.of("target already has NPCs, nothing copied"));
        }
        if (target.exists()) {
            // Even an empty existing file is left alone. The copy below also refuses
            // an existing target, so a concurrently created target cannot be replaced.
            return new Report("npcs", 0, 0,
                    List.of("target already exists, nothing copied"));
        }
        try {
            YamlConfiguration sourceYaml = loadYaml(source);
            ConfigurationSection npcs = sourceYaml.getConfigurationSection("npcs");
            if (npcs == null) {
                return new Report("npcs", 0, 0, List.of("npcs.yml has no npcs section"));
            }
            copyNewFile(source, target);
            return new Report("npcs", npcs.getKeys(false).size(), 0, List.of());
        } catch (Exception e) {
            return new Report("npcs", 0, 0, List.of("error: " + e.getMessage()));
        }
    }

    /* ------------------------------------------------------------------ */
    /* small helpers                                                      */
    /* ------------------------------------------------------------------ */

    /** Stable target id for one legacy active-listing key. */
    static UUID auctionId(String legacyKey) {
        return UUID.nameUUIDFromBytes(("crazyauctions:item:" + legacyKey)
                .getBytes(StandardCharsets.UTF_8));
    }

    /** Copies only to a previously absent target; existing data is never replaced. */
    static void copyNewFile(File source, File target) throws Exception {
        File parent = target.getParentFile();
        if (parent != null) {
            java.nio.file.Files.createDirectories(parent.toPath());
        }
        // Deliberately no REPLACE_EXISTING: the copy's existence check protects a live
        // target even if it appears after the importer's preliminary check.
        java.nio.file.Files.copy(source.toPath(), target.toPath());
    }

    /** Strict YAML loading for import sources and targets; never turn damage into an empty tree. */
    static YamlConfiguration loadYaml(File file) throws Exception {
        if (!file.exists()) {
            return new YamlConfiguration();
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(file);
        return yaml;
    }

    private static boolean validAuctionKey(String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }
        return key.chars().allMatch(c -> c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z'
                || c >= '0' && c <= '9' || c == '_' || c == '-');
    }

    private static boolean nonSection(YamlConfiguration yaml, String path) {
        return yaml.contains(path) && yaml.getConfigurationSection(path) == null;
    }

    /**
     * Keeps legacy fields which have no merged auction equivalent. The old
     * Full-Time scheduler is deliberately not replayed: doing so during an import
     * could delete a persisted item merely because the old plugin was offline.
     * Only scalar metadata is archived; an unfamiliar structured field is rejected
     * and reported instead of being silently discarded or overwriting target data.
     */
    private static void archiveAuctionMetadata(YamlConfiguration source, YamlConfiguration target,
                                                String sourcePath, String archivePath,
                                                List<String> notes, String... mappedFields) {
        ConfigurationSection record = source.getConfigurationSection(sourcePath);
        if (record == null) {
            throw new IllegalArgumentException("legacy record is not a YAML section");
        }
        List<String> mapped = List.of(mappedFields);
        Map<String, Object> metadata = new LinkedHashMap<>();
        for (String field : record.getKeys(false)) {
            if (mapped.contains(field)) {
                continue;
            }
            if (!validAuctionKey(field)) {
                throw new IllegalArgumentException("unsafe legacy metadata field");
            }
            Object value = record.get(field);
            if (value == null) {
                continue;
            }
            if (!(value instanceof String || value instanceof Number || value instanceof Boolean)) {
                throw new IllegalArgumentException("unsupported structured legacy metadata field " + field);
            }
            metadata.put(field, value);
        }
        if (metadata.isEmpty()) {
            return;
        }
        Object existingArchive = target.get(archivePath);
        if (existingArchive != null && !(existingArchive instanceof ConfigurationSection)) {
            throw new IllegalArgumentException("target metadata archive is not a YAML section");
        }
        boolean preservedExisting = false;
        for (Map.Entry<String, Object> entry : metadata.entrySet()) {
            String field = entry.getKey();
            String targetPath = archivePath + "." + field;
            if (target.contains(targetPath)) {
                preservedExisting = true;
            } else {
                target.set(targetPath, entry.getValue());
            }
        }
        String note = sourcePath + ": unported metadata archived ("
                + String.join(", ", metadata.keySet())
                + "); legacy Full-Time lifecycle is not replayed";
        if (preservedExisting) {
            note += "; existing archive values were left unchanged";
        }
        notes.add(note);
    }

    private static UUID auctionUuid(String value) {
        if (value == null) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Exact integral YAML value, without the truncating double conversion used by num(). */
    static Long exactLong(Object value) {
        if (value instanceof BigDecimal number) {
            try {
                return number.longValueExact();
            } catch (ArithmeticException e) {
                return null;
            }
        }
        if (value instanceof Byte || value instanceof Short
                || value instanceof Integer || value instanceof Long) {
            return ((Number) value).longValue();
        }
        if (value instanceof Float || value instanceof Double) {
            double number = ((Number) value).doubleValue();
            if (!Double.isFinite(number) || number != Math.rint(number)
                    || number < -0x1.0p63 || number >= 0x1.0p63) {
                return null;
            }
            return (long) number;
        }
        if (value instanceof String text) {
            try {
                return Long.valueOf(text.trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    /**
     * Returns the legacy item payload in the module's Base64 representation.
     * String payloads are checked for Base64 syntax and otherwise copied verbatim;
     * the auction loader remains responsible for deserializing the item bytes.
     */
    static String auctionItem(ConfigurationSection source, String path) {
        Object value = source.get(path);
        if (value instanceof String encoded) {
            if (encoded.isBlank()) {
                throw new IllegalArgumentException("empty item payload");
            }
            Base64.getDecoder().decode(encoded);
            return encoded;
        }
        ItemStack stack = null;
        if (value instanceof ItemStack item) {
            stack = item;
        } else if (value instanceof ConfigurationSection) {
            stack = source.getItemStack(path);
        }
        if (stack == null) {
            throw new IllegalArgumentException("item is not serialized item data");
        }
        return Base64.getEncoder().encodeToString(stack.serializeAsBytes());
    }

    /** Normalizes a legacy UUID before using it as a YAML path segment. */
    private static String rewardUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value).toString();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static void archiveRewardJson(YamlConfiguration yaml, String archive,
                                          String module, String json) {
        if (json != null) {
            yaml.set(archive + "." + module, json);
        }
    }

    /**
     * Converts one LushRewards user without touching a server or a database.
     *
     * <p>The old daily playtime module stores global-minute timestamps. Its current
     * window is {@code total - previousDayEndPlaytime}; the last claimed window is
     * {@code lastCollectedPlaytime - previousDayEndPlaytime}. The merged module uses
     * the latter as a migration marker and derives its goal counters from the goals
     * it actually loaded. An expired daily window is reset instead of being carried
     * into the new module, which would otherwise grant old rewards a second time.
     *
     * <p>The separate global-playtime module and the date-based daily collection are
     * deliberately not interpreted as goal ids. Their original JSON is archived by
     * the caller. Daily dayNum is advanced when the legacy row says that the latest
     * join day was already claimed, matching the merged module's next-day counter.
     */
    static Map<String, Object> rewardUserValues(String totalJson, String dailyPlaytimeJson,
                                                 String globalPlaytimeJson, String dailyJson,
                                                 LocalDate today) {
        return rewardUserValues(totalJson, dailyPlaytimeJson, globalPlaytimeJson, dailyJson,
                today, ZoneId.systemDefault());
    }

    static Map<String, Object> rewardUserValues(String totalJson, String dailyPlaytimeJson,
                                                 String globalPlaytimeJson, String dailyJson,
                                                 LocalDate today, ZoneId zone) {
        if (today == null || zone == null) {
            throw new IllegalArgumentException("missing import date or timezone");
        }
        Map<String, Object> total = rewardJson(totalJson, "user");
        long totalMinutes = rewardLong(total, "minutesPlayed");
        if (totalMinutes < 0) {
            throw new IllegalArgumentException("negative minutesPlayed");
        }
        Map<String, Object> dailyPlaytime = optionalRewardJson(dailyPlaytimeJson, "daily playtime");
        Map<String, Object> globalPlaytime = optionalRewardJson(globalPlaytimeJson, "global playtime");
        Map<String, Object> daily = optionalRewardJson(dailyJson, "daily rewards");

        // Although global goals are not ported yet, validate a present payload so a
        // corrupt row is reported rather than silently imported as a healthy user.
        if (globalPlaytime != null) {
            long previous = rewardLong(globalPlaytime, "previousDayEndPlaytime");
            long last = rewardLong(globalPlaytime, "lastCollectedPlaytime");
            LocalDate start = rewardDate(globalPlaytime, "startDate", true);
            requireRewardDateNotFuture(start, today, "global startDate");
            if (previous < 0 || last < previous || last > totalMinutes || previous > totalMinutes) {
                throw new IllegalArgumentException("inconsistent global playtime data");
            }
        }

        Map<String, Object> values = new LinkedHashMap<>();
        values.put("playtime-total", totalMinutes);
        boolean currentPlaytimeWindow = false;
        long claimedPlaytime = 0L;
        if (dailyPlaytime != null) {
            long previous = rewardLong(dailyPlaytime, "previousDayEndPlaytime");
            long last = rewardLong(dailyPlaytime, "lastCollectedPlaytime");
            LocalDate start = rewardDate(dailyPlaytime, "startDate", true);
            requireRewardDateNotFuture(start, today, "daily playtime startDate");
            if (previous < 0 || last < previous || last > totalMinutes || previous > totalMinutes) {
                throw new IllegalArgumentException("inconsistent daily playtime data");
            }
            currentPlaytimeWindow = start.equals(today);
            values.put("playtime-today", currentPlaytimeWindow ? totalMinutes - previous : 0L);
            values.put("day-start", rewardDateStart(currentPlaytimeWindow ? start : today, zone));
            claimedPlaytime = last - previous;
            values.put("legacy-import.playtime-claimed", claimedPlaytime);
            values.put("legacy-import.playtime-current", currentPlaytimeWindow);
        } else {
            // A disabled/absent old playtime module has no daily window to restore.
            values.put("playtime-today", 0L);
            values.put("day-start", rewardDateStart(today, zone));
            values.put("legacy-import.playtime-current", false);
        }

        int day = 1;
        int streak = 0;
        long lastClaim = 0L;
        if (daily != null) {
            long legacyDay = rewardLong(daily, "dayNum");
            long legacyStreak = rewardLong(daily, "streak");
            long highestStreak = rewardLong(daily, "highestStreak");
            LocalDate start = rewardDate(daily, "startDate", true);
            LocalDate lastJoin = rewardDate(daily, "lastJoinDate", true);
            LocalDate lastCollected = rewardDate(daily, "lastCollectedDate", false);
            requireRewardDateNotFuture(start, today, "daily startDate");
            requireRewardDateNotFuture(lastJoin, today, "daily lastJoinDate");
            if (lastCollected != null) {
                requireRewardDateNotFuture(lastCollected, today, "daily lastCollectedDate");
            }
            if (legacyDay < 1 || legacyDay > Integer.MAX_VALUE
                    || legacyStreak < 0 || legacyStreak > Integer.MAX_VALUE
                    || highestStreak < 0 || highestStreak > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("invalid daily reward progress");
            }
            validateRewardDayList(daily);
            boolean claimedOnLatestJoin = lastCollected != null
                    && !lastCollected.isBefore(lastJoin);
            long mappedDay = legacyDay + (claimedOnLatestJoin ? 1L : 0L);
            if (mappedDay > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("daily reward day overflow");
            }
            day = (int) mappedDay;
            streak = (int) legacyStreak;
            if (lastCollected != null) {
                lastClaim = rewardDateStart(lastCollected, zone);
            }
        }
        values.put("day", day);
        values.put("streak", streak);
        values.put("last-claim", lastClaim);
        // claimedPlaytime is intentionally a migration marker, not claimed-goals:
        // collectedDays belongs to a different, unported reward module.
        return values;
    }

    private static Map<String, Object> optionalRewardJson(String raw, String label) {
        return raw == null ? null : rewardJson(raw, label);
    }

    private static Map<String, Object> rewardJson(String raw, String label) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(label + " JSON is missing");
        }
        try {
            return LegacyJson.object(raw);
        } catch (Exception e) {
            throw new IllegalArgumentException(label + " JSON is malformed", e);
        }
    }

    private static long rewardLong(Map<String, Object> json, String key) {
        Long value = exactLong(json.get(key));
        if (value == null) {
            throw new IllegalArgumentException("invalid or missing " + key);
        }
        return value;
    }

    private static LocalDate rewardDate(Map<String, Object> json, String key, boolean required) {
        Object raw = json.get(key);
        if (raw == null) {
            if (required) {
                throw new IllegalArgumentException("missing " + key);
            }
            return null;
        }
        try {
            return LocalDate.parse(String.valueOf(raw).trim(), DateTimeFormatter.ISO_LOCAL_DATE);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("invalid " + key, e);
        }
    }

    private static void requireRewardDateNotFuture(LocalDate date, LocalDate today, String label) {
        if (date.isAfter(today)) {
            throw new IllegalArgumentException(label + " is in the future");
        }
    }

    private static long rewardDateStart(LocalDate date, ZoneId zone) {
        long value = date.atStartOfDay(zone).toInstant().toEpochMilli();
        // Zero is the merged module's "not claimed / not initialized" sentinel.
        return value == 0L ? 1L : value;
    }

    private static void validateRewardDayList(Map<String, Object> daily) {
        Object raw = daily.get("collectedDays");
        if (raw == null) {
            return;
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("invalid collectedDays");
        }
        for (Object entry : list) {
            Long day = exactLong(entry);
            if (day == null || day < 1 || day > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("invalid collectedDays entry");
            }
        }
    }

    private static String auctionReason(Exception e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    /**
     * Reads a numeric JSON field, tolerating floats and missing keys.
     *
     * <p>Package-private so a test can pin it. The number is read by scanning the
     * characters that can appear in one, then parsed. Two things this has to get right:
     * exponent notation ({@code 1.0E7}) is a single number, not a {@code 1} followed by
     * noise - truncating it would silently divide the playtime by ten million - and a
     * value too large to represent ({@code 1e999}) parses to infinity, which casts to
     * {@link Long#MAX_VALUE} rather than failing. Both are returned as 0 here.
     */
    static long longValue(String json, String key) {
        if (json == null) {
            return 0;
        }
        String marker = "\"" + key + "\":";
        int start = json.indexOf(marker);
        if (start < 0) {
            return 0;
        }
        start += marker.length();
        int end = start;
        while (end < json.length() && (Character.isDigit(json.charAt(end))
                || json.charAt(end) == '-' || json.charAt(end) == '+'
                || json.charAt(end) == '.' || json.charAt(end) == 'e' || json.charAt(end) == 'E')) {
            end++;
        }
        try {
            double parsed = Double.parseDouble(json.substring(start, end));
            return Double.isFinite(parsed) ? (long) parsed : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Reads {@code "key":[1,2,3]} into a list of integers. */
    private static List<Integer> intList(String json, String key) {
        List<Integer> result = new ArrayList<>();
        if (json == null) {
            return result;
        }
        String marker = "\"" + key + "\":[";
        int start = json.indexOf(marker);
        if (start < 0) {
            return result;
        }
        start += marker.length();
        int end = json.indexOf(']', start);
        if (end < 0) {
            return result;
        }
        for (String part : json.substring(start, end).split(",")) {
            try {
                result.add(Integer.parseInt(part.trim()));
            } catch (NumberFormatException ignored) {
                // skip malformed entry
            }
        }
        return result;
    }

    private static List<?> orEmpty(List<?> list) {
        return list == null ? List.of() : list;
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /**
     * Reads one legacy cell as a number, never returning a non-finite value.
     *
     * <p>A {@code "NaN"} or {@code "Infinity"} cell would be copied verbatim into the new
     * YAML, and every later comparison against it is false - the clan would silently stop
     * gaining levels. The same applies to a live {@link Number} that already holds one of
     * those values, so the check sits in front of both paths instead of only the text one.
     *
     * <p>Package-private so a test can pin it; it only reads, never touches the server.
     */
    static double num(Object value) {
        if (value == null) {
            return 0;
        }
        double parsed;
        if (value instanceof Number number) {
            parsed = number.doubleValue();
        } else {
            try {
                parsed = Double.parseDouble(String.valueOf(value));
            } catch (NumberFormatException e) {
                return 0;
            }
        }
        return Double.isFinite(parsed) ? parsed : 0;
    }

    /** Only used by the command layer to describe what will be looked at. */
    public static List<String> supportedSources() {
        return List.of("VRXClans (SQLite)", "InventorySave (yml)", "FancyNpcs (npcs.yml)",
                "AdvancedHunt (SQLite)", "PvPManager (SQLite)", "UJobs (SQLite)",
                "LushRewards (SQLite)", "CrazyAuctions (data.yml)");
    }
}
