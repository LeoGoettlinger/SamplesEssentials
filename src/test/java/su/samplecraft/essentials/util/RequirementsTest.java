package su.samplecraft.essentials.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers {@link Requirements}, the rule both configurable-formula modules consult.
 *
 * <p>These are the outcomes a hand-written arithmetic evaluator produces without
 * throwing: division by zero gives Infinity, 0/0 gives NaN. Neither is caught by an
 * {@code catch (Exception)} around the evaluator, and both break the levelling loop in
 * a way no log line would show.
 */
class RequirementsTest {

    @Nested
    @DisplayName("isUsable")
    class Usable {

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(doubles = {1, 0.5, 100, 1_000_000})
        @DisplayName("accepts a finite positive requirement")
        void acceptsPositive(double needed) {
            assertTrue(Requirements.isUsable(needed));
        }

        @Test
        @DisplayName("rejects a requirement of zero")
        void rejectsZero() {
            // Zero is the dangerous direction: the level loop subtracts nothing and can
            // walk a player to the maximum level in a single tick, paying every reward.
            assertFalse(Requirements.isUsable(0));
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(doubles = {-1, -100.5})
        @DisplayName("rejects a negative requirement")
        void rejectsNegative(double needed) {
            assertFalse(Requirements.isUsable(needed));
        }

        @Test
        @DisplayName("rejects NaN, which a plain range check lets through")
        void rejectsNaN() {
            // The reason this helper exists: "if (needed <= 0)" does not catch NaN,
            // because every comparison against NaN is false.
            assertFalse(Double.NaN <= 0, "precondition: NaN is not <= 0");
            assertFalse(Requirements.isUsable(Double.NaN));
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(doubles = {Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
        @DisplayName("rejects the infinities")
        void rejectsInfinities(double needed) {
            assertFalse(Requirements.isUsable(needed));
        }
    }

    @Nested
    @DisplayName("orFallback")
    class Fallback {

        @Test
        @DisplayName("keeps a usable requirement")
        void keepsUsable() {
            assertEquals(250, Requirements.orFallback(250, 999), 1e-9);
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(doubles = {0, -1, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
        @DisplayName("substitutes the fallback for anything unusable")
        void substitutesFallback(double needed) {
            assertEquals(999, Requirements.orFallback(needed, 999), 1e-9);
        }

        @Test
        @DisplayName("does not validate the fallback")
        void fallbackIsUsedAsGiven() {
            // The fallback is the module's own built-in formula, not config input. If it
            // were wrong the caller has a bug, and silently swapping it again would hide
            // that instead of showing it.
            assertEquals(0, Requirements.orFallback(Double.NaN, 0), 1e-9);
        }
    }
}
