package su.samplecraft.essentials.migrate;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    @Test
    @DisplayName("synthetic active and expired YAML records import once")
    void syntheticRecordsAreImportedIdempotently() {
        String seller = "00000000-0000-0000-0000-000000000001";
        String bidder = "00000000-0000-0000-0000-000000000002";
        String owner = "00000000-0000-0000-0000-000000000003";
        YamlConfiguration source = yaml("""
                Items:
                  "1":
                    Price: 125
                    Time-Till-Expire: 2000
                    Biddable: true
                    Seller: %s
                    SellerName: Seller
                    Item: aGVsbG8=
                    TopBidder: %s
                    TopBidderName: Bidder
                  "2":
                    Price: 50
                    Time-Till-Expire: 1000
                    Biddable: false
                    Seller: %s
                    Item: aGVsbG8=
                    TopBidder: None
                OutOfTime/Cancelled:
                  "7":
                    Seller: %s
                    Item: d29ybGQ=
                """.formatted(seller, bidder, seller, owner));
        YamlConfiguration target = new YamlConfiguration();

        LegacyImporter.Report first = LegacyImporter.convertCrazyAuctions(source, target, 1500L);
        assertEquals(3, first.imported());
        assertEquals(0, first.skipped());
        assertTrue(first.notes().isEmpty(), first.notes().toString());
        UUID bidId = LegacyImporter.auctionId("1");
        UUID sellId = LegacyImporter.auctionId("2");
        assertEquals("BID", target.getString("items." + bidId + ".type"));
        assertEquals(Double.valueOf(125), target.get("items." + bidId + ".price"));
        assertEquals(Double.valueOf(125), target.get("items." + bidId + ".highest-bid"));
        assertEquals(bidder, target.getString("items." + bidId + ".highest-bidder"));
        assertEquals(1500L, target.getLong("items." + bidId + ".listed"));
        assertEquals(2000L, target.getLong("items." + bidId + ".expires"));
        assertEquals("SELL", target.getString("items." + sellId + ".type"));
        assertEquals(Double.valueOf(0), target.get("items." + sellId + ".highest-bid"));
        assertEquals(1000L, target.getLong("items." + sellId + ".listed"));
        assertEquals(List.of("d29ybGQ="), target.getStringList("expired." + owner));

        String afterFirst = target.saveToString();
        LegacyImporter.Report second = LegacyImporter.convertCrazyAuctions(source, target, 1500L);
        assertEquals(0, second.imported());
        assertEquals(3, second.skipped());
        assertEquals(afterFirst, target.saveToString());
        assertEquals(1, target.getStringList("expired." + owner).size());
    }

    @Test
    @DisplayName("bad records are skipped without overwriting existing target data")
    void malformedRecordsPreserveTargetData() {
        String seller = "00000000-0000-0000-0000-000000000001";
        String owner = "00000000-0000-0000-0000-000000000003";
        String brokenOwner = "00000000-0000-0000-0000-000000000004";
        YamlConfiguration source = yaml("""
                Items:
                  "1":
                    Price: 125
                    Time-Till-Expire: 2000
                    Biddable: false
                    Seller: %s
                    Item: aGVsbG8=
                  "2":
                    Price: 12.5
                    Time-Till-Expire: 2000
                    Biddable: false
                    Seller: %s
                    Item: aGVsbG8=
                OutOfTime/Cancelled:
                  "7":
                    Seller: %s
                    Item: bmV3
                  "8":
                    Seller: %s
                    Item: aGVsbG8=
                """.formatted(seller, seller, owner, brokenOwner));
        YamlConfiguration target = new YamlConfiguration();
        UUID existingId = LegacyImporter.auctionId("1");
        target.set("items." + existingId + ".price", 777.0);
        target.set("items." + existingId + ".custom", "keep");
        target.set("expired." + owner, List.of("b2xk"));
        target.set("expired." + brokenOwner, "unreadable");

        LegacyImporter.Report report = LegacyImporter.convertCrazyAuctions(source, target, 1500L);
        assertEquals(1, report.imported());
        assertEquals(3, report.skipped());
        assertEquals(Double.valueOf(777), target.get("items." + existingId + ".price"));
        assertEquals("keep", target.getString("items." + existingId + ".custom"));
        assertFalse(target.contains("items." + LegacyImporter.auctionId("2")));
        assertEquals(List.of("b2xk", "bmV3"), target.getStringList("expired." + owner));
        assertEquals("unreadable", target.get("expired." + brokenOwner));
        assertTrue(report.notes().stream().anyMatch(note -> note.startsWith("Items.2:")));
        assertTrue(report.notes().stream().anyMatch(note -> note.startsWith("OutOfTime/Cancelled.8:")));
    }

    @Test
    @DisplayName("archives unported metadata without replaying legacy expiry deletion")
    void archivesMetadataWithoutReplayingExpiry() {
        String seller = "00000000-0000-0000-0000-000000000001";
        String owner = "00000000-0000-0000-0000-000000000003";
        YamlConfiguration source = yaml("""
                Items:
                  "1":
                    Price: 125
                    Time-Till-Expire: 2000
                    Full-Time: 1000
                    StoreID: 42
                    Biddable: false
                    Seller: %s
                    Item: aGVsbG8=
                    TopBidder: None
                OutOfTime/Cancelled:
                  "7":
                    Seller: %s
                    Item: d29ybGQ=
                    Full-Time: 1000
                    StoreID: 43
                    Price: 50
                """.formatted(seller, owner));
        YamlConfiguration target = new YamlConfiguration();

        LegacyImporter.Report first = LegacyImporter.convertCrazyAuctions(source, target, 1500L);
        assertEquals(2, first.imported());
        assertEquals(0, first.skipped());
        assertEquals(2, first.notes().size(), first.notes().toString());
        assertTrue(first.notes().stream().allMatch(note -> note.contains("Full-Time")));
        assertEquals(1000L, target.getLong(
                "legacy-import.crazyauctions.metadata.items.1.Full-Time"));
        assertEquals(42, target.getInt("legacy-import.crazyauctions.metadata.items.1.StoreID"));
        assertEquals(1000L, target.getLong(
                "legacy-import.crazyauctions.metadata.expired.7.Full-Time"));
        assertEquals(43, target.getInt("legacy-import.crazyauctions.metadata.expired.7.StoreID"));
        assertEquals(50, target.getInt("legacy-import.crazyauctions.metadata.expired.7.Price"));
        assertEquals("aGVsbG8=", target.getString(
                "items." + LegacyImporter.auctionId("1") + ".item"));
        assertEquals(List.of("d29ybGQ="), target.getStringList("expired." + owner));

        String afterFirst = target.saveToString();
        LegacyImporter.Report second = LegacyImporter.convertCrazyAuctions(source, target, 1500L);
        assertEquals(0, second.imported());
        assertEquals(2, second.skipped());
        assertEquals(afterFirst, target.saveToString());
    }

    @Test
    @DisplayName("existing metadata archive values are never overwritten")
    void preservesExistingMetadataArchive() {
        String seller = "00000000-0000-0000-0000-000000000001";
        YamlConfiguration source = yaml("""
                Items:
                  "1":
                    Price: 125
                    Time-Till-Expire: 2000
                    Full-Time: 1000
                    StoreID: 42
                    Biddable: false
                    Seller: %s
                    Item: aGVsbG8=
                    TopBidder: None
                """.formatted(seller));
        YamlConfiguration target = new YamlConfiguration();
        target.set("legacy-import.crazyauctions.metadata.items.1.Full-Time", 777L);

        LegacyImporter.Report report = LegacyImporter.convertCrazyAuctions(source, target, 1500L);
        assertEquals(1, report.imported());
        assertEquals(777L, target.getLong(
                "legacy-import.crazyauctions.metadata.items.1.Full-Time"));
        assertEquals(42, target.getInt("legacy-import.crazyauctions.metadata.items.1.StoreID"));
        assertTrue(report.notes().stream().anyMatch(note -> note.contains("left unchanged")));
    }

    @Test
    @DisplayName("an unreadable metadata archive root is preserved and reported")
    void invalidMetadataArchiveRootIsNotOverwritten() {
        String seller = "00000000-0000-0000-0000-000000000001";
        YamlConfiguration source = yaml("""
                Items:
                  "1":
                    Price: 125
                    Time-Till-Expire: 2000
                    Full-Time: 1000
                    Biddable: false
                    Seller: %s
                    Item: aGVsbG8=
                    TopBidder: None
                """.formatted(seller));
        YamlConfiguration target = new YamlConfiguration();
        target.set("legacy-import.crazyauctions.metadata", "unreadable");

        LegacyImporter.Report report = LegacyImporter.convertCrazyAuctions(source, target, 1500L);
        assertEquals(0, report.imported());
        assertEquals("unreadable", target.get("legacy-import.crazyauctions.metadata"));
        assertFalse(report.notes().isEmpty());
    }

    @Test
    @DisplayName("a non-section target root is preserved and reported")
    void invalidTargetRootIsNotOverwritten() {
        YamlConfiguration source = yaml("""
                Items:
                  "1":
                    Price: 125
                    Time-Till-Expire: 2000
                    Biddable: false
                    Seller: 00000000-0000-0000-0000-000000000001
                    Item: aGVsbG8=
                """);
        YamlConfiguration target = new YamlConfiguration();
        target.set("items", "unreadable");

        LegacyImporter.Report report = LegacyImporter.convertCrazyAuctions(source, target, 1500L);
        assertEquals(0, report.imported());
        assertEquals("unreadable", target.get("items"));
        assertFalse(report.notes().isEmpty());
    }

    private static YamlConfiguration yaml(String contents) {
        try {
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(contents);
            return yaml;
        } catch (Exception e) {
            throw new AssertionError("invalid synthetic YAML fixture", e);
        }
    }
}
