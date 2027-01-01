package su.samplecraft.essentials.module;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Tests the numeric fallback shared by module configuration readers. */
class EssentialsModuleTest {

    @Nested
    @DisplayName("finiteOrDefault")
    class FiniteOrDefault {

        @Test
        @DisplayName("keeps finite values, including zero and negatives")
        void keepsFiniteValues() {
            assertEquals(0, EssentialsModule.finiteOrDefault(0, 10), 1e-9);
            assertEquals(-2.5, EssentialsModule.finiteOrDefault(-2.5, 10), 1e-9);
            assertEquals(4.5, EssentialsModule.finiteOrDefault(4.5, 10), 1e-9);
        }

        @Test
        @DisplayName("replaces NaN")
        void replacesNaN() {
            assertEquals(10, EssentialsModule.finiteOrDefault(Double.NaN, 10), 1e-9);
        }

        @Test
        @DisplayName("replaces both infinities")
        void replacesInfinities() {
            assertEquals(10, EssentialsModule.finiteOrDefault(Double.POSITIVE_INFINITY, 10), 1e-9);
            assertEquals(10, EssentialsModule.finiteOrDefault(Double.NEGATIVE_INFINITY, 10), 1e-9);
        }
    }
}
