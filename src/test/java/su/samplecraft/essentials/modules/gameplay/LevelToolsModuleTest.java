package su.samplecraft.essentials.modules.gameplay;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Tests the numeric parsing used by LevelTools reward profiles. */
class LevelToolsModuleTest {

    @Nested
    @DisplayName("reward numbers")
    class RewardNumbers {

        @Test
        @DisplayName("accepts an integer enchant level")
        void acceptsEnchantLevel() {
            assertEquals(Integer.valueOf(2), LevelToolsModule.parseRewardInt("2"));
            assertEquals(Integer.valueOf(-1), LevelToolsModule.parseRewardInt(" -1 "));
        }

        @Test
        @DisplayName("rejects a malformed or missing enchant level")
        void rejectsBadEnchantLevel() {
            assertNull(LevelToolsModule.parseRewardInt("two"));
            assertNull(LevelToolsModule.parseRewardInt(""));
            assertNull(LevelToolsModule.parseRewardInt(null));
        }

        @Test
        @DisplayName("accepts finite positive and negative attribute amounts")
        void acceptsFiniteAttributeAmount() {
            assertEquals(Double.valueOf(10), LevelToolsModule.parseRewardDouble("10"));
            assertEquals(Double.valueOf(-0.5), LevelToolsModule.parseRewardDouble(" -0.5 "));
        }

        @Test
        @DisplayName("rejects NaN and both infinities")
        void rejectsNonFiniteAttributeAmount() {
            assertNull(LevelToolsModule.parseRewardDouble("NaN"));
            assertNull(LevelToolsModule.parseRewardDouble("Infinity"));
            assertNull(LevelToolsModule.parseRewardDouble("-Infinity"));
        }

        @Test
        @DisplayName("rejects malformed and missing attribute amounts")
        void rejectsBadAttributeAmount() {
            assertNull(LevelToolsModule.parseRewardDouble("ten"));
            assertNull(LevelToolsModule.parseRewardDouble(""));
            assertNull(LevelToolsModule.parseRewardDouble(null));
        }
    }
}
