package su.samplecraft.essentials.migrate;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Strict file loading shared by the legacy importers. */
class LegacyImporterFileTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("missing files produce an empty configuration without creating them")
    void missingFile() throws Exception {
        Path file = tempDir.resolve("missing.yml");
        YamlConfiguration yaml = LegacyImporter.loadYaml(file.toFile());

        assertTrue(yaml.getKeys(false).isEmpty());
        assertTrue(Files.notExists(file));
    }

    @Test
    @DisplayName("valid YAML retains its values")
    void validFile() throws Exception {
        Path file = tempDir.resolve("valid.yml");
        Files.writeString(file, "players:\n  uuid:\n    pvp: false\n");

        YamlConfiguration yaml = LegacyImporter.loadYaml(file.toFile());
        assertFalse(yaml.getBoolean("players.uuid.pvp"));
    }

    @Test
    @DisplayName("NPC copy never replaces an existing target")
    void existingTargetIsNotOverwritten() throws Exception {
        Path source = tempDir.resolve("source.yml");
        Path target = tempDir.resolve("target.yml");
        Files.writeString(source, "npcs:\n  imported:\n    name: Imported\n");
        String live = "npcs:\n  live:\n    name: Live\n";
        Files.writeString(target, live);

        assertThrows(java.nio.file.FileAlreadyExistsException.class,
                () -> LegacyImporter.copyNewFile(source.toFile(), target.toFile()));
        assertEquals(live, Files.readString(target));
    }

    @Test
    @DisplayName("NPC copy still creates a missing target")
    void missingTargetCanBeCopied() throws Exception {
        Path source = tempDir.resolve("source.yml");
        Path target = tempDir.resolve("nested/target.yml");
        String contents = "npcs:\n  imported:\n    name: Imported\n";
        Files.writeString(source, contents);

        LegacyImporter.copyNewFile(source.toFile(), target.toFile());
        assertEquals(contents, Files.readString(target));
    }

    @Test
    @DisplayName("malformed YAML is reported instead of becoming an empty tree")
    void malformedFile() throws Exception {
        Path file = tempDir.resolve("broken.yml");
        String contents = "players: [not-closed\n";
        Files.writeString(file, contents);

        assertThrows(Exception.class, () -> LegacyImporter.loadYaml(file.toFile()));
        assertEquals(contents, Files.readString(file));
    }
}
