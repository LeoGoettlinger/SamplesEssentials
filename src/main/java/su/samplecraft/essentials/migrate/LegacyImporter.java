package su.samplecraft.essentials.migrate;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import su.samplecraft.essentials.SamplesEssentials;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
 * </ul>
 * Every other legacy folder either holds no player data (SetHomeGUI ships
 * configs only, Protect ships schematics only) or belongs to a plugin that stays
 * standalone (GravesX uses an H2 database the module does not replace).
 */
public final class LegacyImporter {

    private final SamplesEssentials plugin;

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
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(target);
        int imported = 0;
        int skipped = 0;
        List<String> notes = new ArrayList<>();
        try (Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + database.getAbsolutePath())) {
            Map<String, List<Object[]>> members = readMembers(connection);
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery("SELECT * FROM vrx_clans")) {
                ResultSetMetaData meta = rows.getMetaData();
                while (rows.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= meta.getColumnCount(); i++) {
                        row.put(meta.getColumnName(i), rows.getObject(i));
                    }
                    String name = str(row.get("name"));
                    if (name == null || name.isBlank()) {
                        continue;
                    }
                    String path = "clans." + name.toLowerCase(Locale.ROOT);
                    if (yaml.getConfigurationSection(path) != null) {
                        skipped++;
                        continue;
                    }
                    writeClan(yaml, path, name, row, members.getOrDefault(name, List.of()));
                    imported++;
                }
            }
            yaml.save(target);
        } catch (Exception e) {
            notes.add("error: " + e.getMessage());
        }
        return new Report("clans", imported, skipped, notes);
    }

    private Map<String, List<Object[]>> readMembers(Connection connection) throws Exception {
        Map<String, List<Object[]>> members = new LinkedHashMap<>();
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT uuid, clan_name, rank FROM vrx_members")) {
            while (rows.next()) {
                members.computeIfAbsent(str(rows.getString("clan_name")), key -> new ArrayList<>())
                        .add(new Object[]{str(rows.getString("uuid")), str(rows.getString("rank"))});
            }
        }
        return members;
    }

    private void writeClan(YamlConfiguration yaml, String path, String name,
                           Map<String, Object> row, List<Object[]> members) {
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
        for (Object[] member : members) {
            String uuid = (String) member[0];
            String rank = (String) member[1];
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
            if (target.isFile()) {
                skipped++;
                continue;
            }
            try {
                YamlConfiguration old = YamlConfiguration.loadConfiguration(source);
                YamlConfiguration converted = new YamlConfiguration();
                ConfigurationSection inventory = old.getConfigurationSection("inventory");
                if (inventory == null) {
                    // already in the new flat layout
                    converted = old;
                } else {
                    converted.set("contents", inventory.getList("contents"));
                    converted.set("armor", inventory.getList("armors"));
                    converted.set("extra", inventory.getList("extras"));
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
        YamlConfiguration existing = YamlConfiguration.loadConfiguration(target);
        ConfigurationSection present = existing.getConfigurationSection("npcs");
        if (present != null && !present.getKeys(false).isEmpty()) {
            // never overwrite a live NPC set; the module already migrated on enable
            return new Report("npcs", 0, present.getKeys(false).size(),
                    List.of("target already has NPCs, nothing copied"));
        }
        try {
            YamlConfiguration sourceYaml = YamlConfiguration.loadConfiguration(source);
            ConfigurationSection npcs = sourceYaml.getConfigurationSection("npcs");
            if (npcs == null) {
                return new Report("npcs", 0, 0, List.of("npcs.yml has no npcs section"));
            }
            java.nio.file.Files.createDirectories(target.getParentFile().toPath());
            java.nio.file.Files.copy(source.toPath(), target.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return new Report("npcs", npcs.getKeys(false).size(), 0, List.of());
        } catch (Exception e) {
            return new Report("npcs", 0, 0, List.of("error: " + e.getMessage()));
        }
    }

    /* ------------------------------------------------------------------ */
    /* small helpers                                                      */
    /* ------------------------------------------------------------------ */

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static double num(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value == null) {
            return 0;
        }
        try {
            return Double.parseDouble(String.valueOf(value));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Only used by the command layer to describe what will be looked at. */
    public static List<String> supportedSources() {
        return List.of("VRXClans (SQLite)", "InventorySave (yml)", "FancyNpcs (npcs.yml)");
    }
}
