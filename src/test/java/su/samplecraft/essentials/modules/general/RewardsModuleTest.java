package su.samplecraft.essentials.modules.general;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Tests the numeric parsing used by playtime reward goals. */
class RewardsModuleTest {

    @Nested
    @DisplayName("play-minutes")
    class PlayMinutes {

        @Test
        @DisplayName("accepts integral YAML numbers and integer strings")
        void acceptsIntegralValues() {
            assertEquals(Integer.valueOf(15), RewardsModule.parsePlayMinutes(15));
            assertEquals(Integer.valueOf(15), RewardsModule.parsePlayMinutes(15L));
            assertEquals(Integer.valueOf(15), RewardsModule.parsePlayMinutes(15.0));
            assertEquals(Integer.valueOf(15), RewardsModule.parsePlayMinutes(" 15 "));
        }

        @Test
        @DisplayName("retains finite zero and negative values like other numeric settings")
        void retainsZeroAndNegativeValues() {
            assertEquals(Integer.valueOf(0), RewardsModule.parsePlayMinutes(0));
            assertEquals(Integer.valueOf(-1), RewardsModule.parsePlayMinutes("-1"));
        }

        @Test
        @DisplayName("rejects fractions, overflow and non-finite numbers")
        void rejectsUnusableNumbers() {
            assertNull(RewardsModule.parsePlayMinutes(15.5));
            assertNull(RewardsModule.parsePlayMinutes((double) Integer.MAX_VALUE + 1));
            assertNull(RewardsModule.parsePlayMinutes(Long.MAX_VALUE));
            assertNull(RewardsModule.parsePlayMinutes(Double.NaN));
            assertNull(RewardsModule.parsePlayMinutes(Double.POSITIVE_INFINITY));
            assertNull(RewardsModule.parsePlayMinutes(Double.NEGATIVE_INFINITY));
        }

        @Test
        @DisplayName("rejects malformed and missing values")
        void rejectsMalformedValues() {
            assertNull(RewardsModule.parsePlayMinutes("fifteen"));
            assertNull(RewardsModule.parsePlayMinutes(""));
            assertNull(RewardsModule.parsePlayMinutes(null));
        }
    }

    @Nested
    @DisplayName("daily reward day keys")
    class DailyDayKeys {

        @Test
        @DisplayName("reads the original day-N/on-day-num format")
        void readsOriginalFormat() {
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("day-1.on-day-num", 1);
            yaml.set("day-30.on-day-num", "30");
            assertEquals(Integer.valueOf(1), RewardsModule.dailyDay(yaml, "day-1"));
            assertEquals(Integer.valueOf(30), RewardsModule.dailyDay(yaml, "day-30"));
        }

        @Test
        @DisplayName("retains numeric keys and rejects malformed day definitions")
        void rejectsMalformedKeys() {
            YamlConfiguration yaml = new YamlConfiguration();
            assertEquals(Integer.valueOf(7), RewardsModule.dailyDay(yaml, "7"));
            yaml.set("day-x.on-day-num", "not-a-day");
            assertNull(RewardsModule.dailyDay(yaml, "day-x"));
            assertNull(RewardsModule.dailyDay(yaml, "day-without-number"));
        }
    }

    @Nested
    @DisplayName("playtime reward ranges")
    class PlaytimeRanges {

        @Test
        @DisplayName("one-shot goals become available once")
        void oneShotGoals() {
            assertEquals(0L, RewardsModule.amountAvailableAt(14, 15, 0, null));
            assertEquals(1L, RewardsModule.amountAvailableAt(15, 15, 0, null));
            assertEquals(1L, RewardsModule.amountAvailableAt(60, 15, 0, null));
        }

        @Test
        @DisplayName("repeat frequency grants at the start and every interval")
        void repeatedGoals() {
            assertEquals(0L, RewardsModule.amountAvailableAt(59, 60, 30, null));
            assertEquals(1L, RewardsModule.amountAvailableAt(60, 60, 30, null));
            assertEquals(1L, RewardsModule.amountAvailableAt(89, 60, 30, null));
            assertEquals(2L, RewardsModule.amountAvailableAt(90, 60, 30, null));
            assertEquals(3L, RewardsModule.amountAvailableAt(120, 60, 30, null));
        }

        @Test
        @DisplayName("repeats-until limits both implied and explicit repeats")
        void boundedGoals() {
            assertEquals(1L, RewardsModule.amountAvailableAt(30, 30, 0, 32));
            assertEquals(2L, RewardsModule.amountAvailableAt(31, 30, 0, 32));
            assertEquals(3L, RewardsModule.amountAvailableAt(32, 30, 0, 32));
            assertEquals(3L, RewardsModule.amountAvailableAt(33, 30, 0, 32));
            assertEquals(3L, RewardsModule.amountAvailableAt(180, 60, 30, 120));
            assertEquals(0L, RewardsModule.amountAvailableAt(30, 30, 0, 25));
        }

        @Test
        @DisplayName("large playtime values saturate instead of wrapping")
        void overflowIsSafe() {
            assertEquals(Long.MAX_VALUE,
                    RewardsModule.amountAvailableAt(Long.MAX_VALUE, Integer.MIN_VALUE, 1, null));
        }
    }

    @Nested
    @DisplayName("legacy LushRewards playtime ranges")
    class LegacyPlaytimeRanges {

        @Test
        @DisplayName("one-shot goals retain the old strict threshold")
        void oneShotUsesLegacyThreshold() {
            assertEquals(0L, RewardsModule.legacyAmountAvailableAt(15, 15, 0, null));
            assertEquals(1L, RewardsModule.legacyAmountAvailableAt(16, 15, 0, null));
            assertEquals(1L, RewardsModule.legacyAmountAvailableAt(60, 15, 0, null));
        }

        @Test
        @DisplayName("repeated and bounded goals retain their original counts")
        void repeatedGoals() {
            assertEquals(1L, RewardsModule.legacyAmountAvailableAt(60, 60, 30, null));
            assertEquals(2L, RewardsModule.legacyAmountAvailableAt(90, 60, 30, null));
            assertEquals(3L, RewardsModule.legacyAmountAvailableAt(120, 60, 30, null));
            assertEquals(2L, RewardsModule.legacyAmountAvailableAt(180, 60, 30, 120));
            assertEquals(0L, RewardsModule.legacyAmountAvailableAt(30, 30, 0, 25));
        }

        @Test
        @DisplayName("large legacy values saturate instead of wrapping")
        void overflowIsSafe() {
            assertEquals(Long.MAX_VALUE,
                    RewardsModule.legacyAmountAvailableAt(Long.MAX_VALUE, Integer.MIN_VALUE, 1, null));
        }
    }
}
