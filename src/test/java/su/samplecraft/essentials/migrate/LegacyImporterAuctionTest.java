package su.samplecraft.essentials.migrate;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Tests the pure conversions used by the CrazyAuctions YAML importer. */
class LegacyImporterAuctionTest {

    @Test
    @DisplayName("legacy listing ids are stable and distinct")
    void stableAuctionIds() {
        UUID first = LegacyImporter.auctionId("1");
        assertEquals(first, LegacyImporter.auctionId("1"));
        assertNotEquals(first, LegacyImporter.auctionId("2"));
    }

    @Test
    @DisplayName("exact legacy numbers accept integers and integral strings only")
    void exactNumbers() {
        assertEquals(Long.valueOf(123), LegacyImporter.exactLong(123));
        assertEquals(Long.valueOf(123), LegacyImporter.exactLong(123.0));
        assertEquals(Long.valueOf(123), LegacyImporter.exactLong(" 123 "));
        assertNull(LegacyImporter.exactLong(123.5));
        assertNull(LegacyImporter.exactLong(Double.NaN));
        assertNull(LegacyImporter.exactLong("not-a-number"));
        assertNull(LegacyImporter.exactLong(null));
    }

    @Test
    @DisplayName("string item payloads are copied without changing their bytes")
    void copiesItemPayload() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("Items.1.Item", "aGVsbG8=");
        assertEquals("aGVsbG8=", LegacyImporter.auctionItem(yaml, "Items.1.Item"));
    }

    @Test
    @DisplayName("missing or malformed item payloads are refused")
    void rejectsItemPayload() {
        YamlConfiguration yaml = new YamlConfiguration();
        assertThrows(IllegalArgumentException.class,
                () -> LegacyImporter.auctionItem(yaml, "Items.1.Item"));
        yaml.set("Items.1.Item", "not base64!");
        assertThrows(IllegalArgumentException.class,
                () -> LegacyImporter.auctionItem(yaml, "Items.1.Item"));
        yaml.set("Items.1.Item", " ");
        assertThrows(IllegalArgumentException.class,
                () -> LegacyImporter.auctionItem(yaml, "Items.1.Item"));
    }
}
