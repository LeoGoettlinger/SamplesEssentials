package su.samplecraft.essentials.migrate;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Synthetic LushRewards rows; no server or shipped player database is needed. */
class LegacyImporterRewardsTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 21);
    private static final ZoneId UTC = ZoneId.of("UTC");
    private static final String TOTAL = "{\"username\":\"Test\",\"minutesPlayed\":2892}";

    @Nested
    @DisplayName("LushRewards user conversion")
    class Conversion {

        @Test
        @DisplayName("keeps the current daily window and its claimed playtime")
        void currentWindow() {
            Map<String, Object> values = LegacyImporter.rewardUserValues(TOTAL,
                    "{\"lastCollectedPlaytime\":2885,\"startDate\":\"2026-11-21\","
                            + "\"previousDayEndPlaytime\":2865}",
                    "{\"lastCollectedPlaytime\":2564,\"startDate\":\"2026-01-12\","
                            + "\"previousDayEndPlaytime\":0}",
                    "{\"startDate\":\"2026-01-12\",\"lastJoinDate\":\"2026-11-21\","
                            + "\"lastCollectedDate\":\"2026-11-21\",\"collectedDays\":[1,2,3],"
                            + "\"dayNum\":4,\"streak\":3,\"highestStreak\":3}", TODAY, UTC);

            assertEquals(2892L, values.get("playtime-total"));
            assertEquals(27L, values.get("playtime-today"));
            assertEquals(20L, values.get("legacy-import.playtime-claimed"));
            assertEquals(Boolean.TRUE, values.get("legacy-import.playtime-current"));
            // The legacy row claimed day 4 on its latest join day. The merged
            // module stores the next day to claim, not the last claimed day.
            assertEquals(5, values.get("day"));
            assertEquals(3, values.get("streak"));
            assertEquals(TODAY.atStartOfDay(UTC).toInstant().toEpochMilli(),
                    values.get("last-claim"));
            assertFalse(values.containsKey("claimed-goals"));
            assertFalse(values.containsKey("collectedDays"));
        }

        @Test
        @DisplayName("resets an expired daily window instead of paying old goals again")
        void expiredWindow() {
            Map<String, Object> values = LegacyImporter.rewardUserValues(TOTAL,
                    "{\"lastCollectedPlaytime\":2885,\"startDate\":\"2026-11-20\","
                            + "\"previousDayEndPlaytime\":2865}", null, null, TODAY, UTC);

            assertEquals(0L, values.get("playtime-today"));
            assertEquals(Boolean.FALSE, values.get("legacy-import.playtime-current"));
            assertEquals(TODAY.atStartOfDay(UTC).toInstant().toEpochMilli(),
                    values.get("day-start"));
            assertEquals(2892L, values.get("playtime-total"));
        }

        @Test
        @DisplayName("supports a user whose optional old modules are absent")
        void absentOptionalModules() {
            Map<String, Object> values = LegacyImporter.rewardUserValues(TOTAL,
                    null, null, null, TODAY, UTC);

            assertEquals(2892L, values.get("playtime-total"));
            assertEquals(0L, values.get("playtime-today"));
            assertEquals(1, values.get("day"));
            assertEquals(0, values.get("streak"));
            assertEquals(0L, values.get("last-claim"));
            assertEquals(Boolean.FALSE, values.get("legacy-import.playtime-current"));
        }

        @Test
        @DisplayName("does not truncate exponent notation")
        void exponentNumber() {
            Map<String, Object> values = LegacyImporter.rewardUserValues(
                    "{\"minutesPlayed\":1.0E7}", null, null, null, TODAY, UTC);
            assertEquals(10_000_000L, values.get("playtime-total"));
        }

        @Test
        @DisplayName("maps an unclaimed latest join day without advancing dayNum")
        void unclaimedLatestJoinDay() {
            Map<String, Object> values = LegacyImporter.rewardUserValues(TOTAL, null, null,
                    "{\"startDate\":\"2026-01-12\",\"lastJoinDate\":\"2026-11-21\","
                            + "\"lastCollectedDate\":\"2026-11-20\",\"collectedDays\":[],"
                            + "\"dayNum\":4,\"streak\":3,\"highestStreak\":3}", TODAY, UTC);
            assertEquals(4, values.get("day"));
            assertEquals(TODAY.minusDays(1).atStartOfDay(UTC).toInstant().toEpochMilli(),
                    values.get("last-claim"));
        }
    }

    @Nested
    @DisplayName("unsafe LushRewards rows")
    class Rejected {

        @Test
        @DisplayName("rejects fractional, missing and negative playtime")
        void invalidTotal() {
            assertThrows(IllegalArgumentException.class, () -> LegacyImporter.rewardUserValues(
                    "{\"minutesPlayed\":1.5}", null, null, null, TODAY, UTC));
            assertThrows(IllegalArgumentException.class, () -> LegacyImporter.rewardUserValues(
                    "{}", null, null, null, TODAY, UTC));
            assertThrows(IllegalArgumentException.class, () -> LegacyImporter.rewardUserValues(
                    "{\"minutesPlayed\":-1}", null, null, null, TODAY, UTC));
        }

        @Test
        @DisplayName("rejects inconsistent module timestamps")
        void inconsistentPlaytime() {
            assertThrows(IllegalArgumentException.class, () -> LegacyImporter.rewardUserValues(TOTAL,
                    "{\"lastCollectedPlaytime\":3000,\"startDate\":\"2026-11-21\","
                            + "\"previousDayEndPlaytime\":2865}", null, null, TODAY, UTC));
            assertThrows(IllegalArgumentException.class, () -> LegacyImporter.rewardUserValues(TOTAL,
                    "{\"lastCollectedPlaytime\":10,\"startDate\":\"2026-11-21\","
                            + "\"previousDayEndPlaytime\":20}", null, null, TODAY, UTC));
        }

        @Test
        @DisplayName("rejects malformed JSON, dates and collectedDays")
        void malformedFields() {
            assertThrows(IllegalArgumentException.class, () -> LegacyImporter.rewardUserValues(
                    "not json", null, null, null, TODAY, UTC));
            assertThrows(IllegalArgumentException.class, () -> LegacyImporter.rewardUserValues(
                    "{\"minutesPlayed\":2892,\"minutesPlayed\":3}", null, null, null, TODAY, UTC));
            assertThrows(IllegalArgumentException.class, () -> LegacyImporter.rewardUserValues(
                    "{\"minutesPlayed\":2892,}", null, null, null, TODAY, UTC));
            assertThrows(IllegalArgumentException.class, () -> LegacyImporter.rewardUserValues(
                    "{\"minutesPlayed\":!!str 2892}", null, null, null, TODAY, UTC));
            assertThrows(IllegalArgumentException.class, () -> LegacyImporter.rewardUserValues(TOTAL,
                    "{\"lastCollectedPlaytime\":1,\"startDate\":\"not-a-date\","
                            + "\"previousDayEndPlaytime\":0}", null, null, TODAY, UTC));
            assertThrows(IllegalArgumentException.class, () -> LegacyImporter.rewardUserValues(TOTAL,
                    null, null,
                    "{\"startDate\":\"2026-01-12\",\"lastJoinDate\":\"2026-11-21\","
                            + "\"collectedDays\":[1,\"bad\"],\"dayNum\":1,\"streak\":1,"
                            + "\"highestStreak\":1}", TODAY, UTC));
        }

        @Test
        @DisplayName("rejects future-dated records rather than hiding clock corruption")
        void futureDate() {
            assertThrows(IllegalArgumentException.class, () -> LegacyImporter.rewardUserValues(TOTAL,
                    "{\"lastCollectedPlaytime\":1,\"startDate\":\"2026-11-22\","
                            + "\"previousDayEndPlaytime\":0}", null, null, TODAY, UTC));
        }
    }
}
