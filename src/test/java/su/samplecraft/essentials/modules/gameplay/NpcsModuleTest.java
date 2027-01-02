package su.samplecraft.essentials.modules.gameplay;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import su.samplecraft.essentials.config.ModuleStorage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** File-level regression tests for the NPC persistence safeguards. */
class NpcsModuleTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("malformed NPC YAML blocks the writer and remains byte for byte intact")
    void malformedFileBlocksSaving() throws Exception {
        Path file = tempDir.resolve("npcs.yml");
        String corrupt = "npcs: [not-closed\n";
        Files.writeString(file, corrupt);
        ModuleStorage storage = new ModuleStorage(null, tempDir.toFile(), "npcs.yml");

        assertTrue(storage.isUnreadable());
        assertFalse(NpcsModule.canSave(storage, false));
        storage.yaml().set("npcs.new.name", "Must not be written");
        storage.save();

        assertEquals(corrupt, Files.readString(file));
    }

    @Test
    @DisplayName("a scalar npcs root is invalid rather than an empty section")
    void scalarRootIsRejected() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("npcs", "not-a-section");
        assertTrue(NpcsModule.hasInvalidRoot(yaml));

        yaml.set("npcs", null);
        yaml.set("npcs.good.name", "Good");
        assertFalse(NpcsModule.hasInvalidRoot(yaml));
        assertTrue(NpcsModule.canSave(new ModuleStorage(null, tempDir.toFile(), "new.yml"), false));
    }

    @Test
    @DisplayName("a scalar nested location is not silently replaced by a section")
    void scalarNestedLocationIsRejected() {
        YamlConfiguration yaml = new YamlConfiguration();
        var npc = yaml.createSection("npcs.good");
        npc.set("location", "broken-raw-value");

        assertTrue(NpcsModule.hasScalarChild(npc, "location"));
        npc.set("location", null);
        npc.set("location.x", 1);
        assertFalse(NpcsModule.hasScalarChild(npc, "location"));
    }

    @Test
    @DisplayName("deletion keeps unreadable and unknown raw entries and legacy fields")
    void preservesRawEntriesDuringManagedDeletion() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("npcs.good.name", "Good");
        yaml.set("npcs.good.creator", "legacy-creator");
        yaml.set("npcs.deleted.name", "Deleted");
        yaml.set("npcs.bad", "broken-raw-value");
        yaml.set("npcs.unknown.custom", "keep-me");
        yaml.set("top-level.custom", "keep-me-too");

        boolean changed = NpcsModule.removeDeletedEntries(yaml, "npcs", Set.of("bad"),
                Set.of("good", "deleted"), Set.of("good"));

        assertTrue(changed);
        assertFalse(yaml.contains("npcs.deleted"));
        assertEquals("broken-raw-value", yaml.get("npcs.bad"));
        assertEquals("keep-me", yaml.get("npcs.unknown.custom"));
        assertEquals("keep-me-too", yaml.get("top-level.custom"));

        // A normal field update must not discard unknown legacy data either.
        yaml.set("npcs.good.displayName", "New display name");
        assertEquals("legacy-creator", yaml.get("npcs.good.creator"));
        assertEquals("broken-raw-value", yaml.get("npcs.bad"));
    }
}
