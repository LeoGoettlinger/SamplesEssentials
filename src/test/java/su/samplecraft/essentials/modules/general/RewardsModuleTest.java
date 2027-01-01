package su.samplecraft.essentials.modules.general;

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
}
