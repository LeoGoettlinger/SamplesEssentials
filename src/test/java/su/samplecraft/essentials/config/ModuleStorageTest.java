package su.samplecraft.essentials.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** File-level safeguards for storage which may contain hand-edited or damaged YAML. */
class ModuleStorageTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("malformed YAML survives saves and repeated reloads byte for byte")
    void malformedFileIsNeverOverwritten() throws Exception {
        Path file = tempDir.resolve("users.yml");
        String corrupt = "users: [not-closed\n";
        Files.writeString(file, corrupt);
        ModuleStorage storage = new ModuleStorage(null, tempDir.toFile(), "users.yml");

        storage.yaml().set("users.new.day", 7);
        storage.save();
        assertEquals(corrupt, Files.readString(file));

        storage.reload();
        storage.yaml().set("users.other.day", 8);
        storage.save();
        assertEquals(corrupt, Files.readString(file));
    }

    @Test
    @DisplayName("a repaired reload re-enables writes without losing the new tree")
    void repairedReloadReenablesSaving() throws Exception {
        Path file = tempDir.resolve("users.yml");
        Files.writeString(file, "users:\n  old:\n    day: 1\n");
        ModuleStorage storage = new ModuleStorage(null, tempDir.toFile(), "users.yml");
        storage.yaml().set("users.new.day", 2);
        storage.save();
        assertEquals(2, read(file).getInt("users.new.day"));

        String corrupt = "users: [still-not-closed\n";
        Files.writeString(file, corrupt);
        storage.reload();
        storage.save();
        assertEquals(corrupt, Files.readString(file));

        Files.writeString(file, "users:\n  recovered:\n    day: 3\n");
        storage.reload();
        storage.yaml().set("users.recovered.day", 4);
        storage.save();
        assertEquals(4, read(file).getInt("users.recovered.day"));
    }

    @Test
    @DisplayName("a missing storage file is still created normally")
    void missingFileCanBeCreated() throws Exception {
        Path file = tempDir.resolve("nested/users.yml");
        ModuleStorage storage = new ModuleStorage(null, tempDir.toFile(), "nested/users.yml");
        storage.yaml().set("users.new.day", 1);
        storage.save();

        assertTrue(Files.isRegularFile(file));
        assertEquals(1, read(file).getInt("users.new.day"));
    }

    private static YamlConfiguration read(Path file) throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(file.toFile());
        return yaml;
    }
}
