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
    @DisplayName("malformed YAML is reported instead of becoming an empty tree")
    void malformedFile() throws Exception {
        Path file = tempDir.resolve("broken.yml");
        String contents = "players: [not-closed\n";
        Files.writeString(file, contents);

        assertThrows(Exception.class, () -> LegacyImporter.loadYaml(file.toFile()));
        assertEquals(contents, Files.readString(file));
    }
}
