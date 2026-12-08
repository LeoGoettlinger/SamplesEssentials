package su.samplecraft.essentials.migrate;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the one conversion the legacy importer applies to every number it copies.
 *
 * <p>{@link LegacyImporter#num(Object)} is the funnel: clan bank, xp, kills, deaths,
 * base coordinates and the rewards playtime all pass through it. Its contract is that
 * an unreadable cell becomes zero rather than crashing the import, and - since this
 * change - that a non-finite cell does too.
 *
 * <p>Why that matters: the importer writes straight into the new YAML. A {@code NaN}
 * inside {@code bank} or {@code xp} would be copied verbatim, and every later comparison
 * against it is false - the clan stops gaining levels permanently, with nothing in the
 * log. The import is the one place where a value arrives without ever being typed by an
 * admin, so it is also the place where nobody would look afterwards.
 */
class LegacyImporterConvertTest {

    @Nested
    @DisplayName("numbers that can be copied")
    class Accepted {

        @Test
        @DisplayName("a real number object keeps its value")
        void numberObject() {
            assertEquals(42.0, LegacyImporter.num(Integer.valueOf(42)));
            assertEquals(1.5, LegacyImporter.num(Double.valueOf(1.5)));
        }

        @Test
        @DisplayName("a numeric string is read")
        void numericString() {
            assertEquals(7.0, LegacyImporter.num("7"));
            assertEquals(-12.25, LegacyImporter.num("-12.25"));
            assertEquals(1.0E7, LegacyImporter.num("1.0E7"));
        }

        @Test
        @DisplayName("null is zero, not an error")
        void nullIsZero() {
            assertEquals(0.0, LegacyImporter.num(null));
        }
    }

    @Nested
    @DisplayName("numeric JSON fields")
    class JsonNumbers {

        @Test
        @DisplayName("a plain integer is read")
        void plainInteger() {
            assertEquals(4200L, LegacyImporter.longValue("{\"minutesPlayed\":4200}", "minutesPlayed"));
            assertEquals(-15L, LegacyImporter.longValue("{\"x\":-15}", "x"));
        }

        @Test
        @DisplayName("a decimal is truncated toward zero, like a cast")
        void decimal() {
            assertEquals(42L, LegacyImporter.longValue("{\"minutesPlayed\":42.9}", "minutesPlayed"));
        }

        @Test
        @DisplayName("exponent notation is one number, not a prefix")
        void exponent() {
            // Scanning digits and '.' only stopped at the 'E', so "1.0E7" was read as
            // 1 - a playtime of ten million minutes became one.
            assertEquals(10_000_000L, LegacyImporter.longValue("{\"minutesPlayed\":1.0E7}", "minutesPlayed"));
            assertEquals(10_000_000L, LegacyImporter.longValue("{\"minutesPlayed\":1e7}", "minutesPlayed"));
        }

        @Test
        @DisplayName("a value too large to hold is zero, not a saturated maximum")
        void overflow() {
            // It parses to Infinity; casting Infinity to long gives Long.MAX_VALUE, and a
            // playtime of 292 billion years is worse than no playtime at all.
            assertEquals(0L, LegacyImporter.longValue("{\"minutesPlayed\":1e999}", "minutesPlayed"));
        }

        @Test
        @DisplayName("a missing key or absent value is zero")
        void missing() {
            assertEquals(0L, LegacyImporter.longValue(null, "x"));
            assertEquals(0L, LegacyImporter.longValue("{}", "x"));
            assertEquals(0L, LegacyImporter.longValue("{\"x\":}", "x"));
        }
    }

    @Nested
    @DisplayName("values that cannot be copied become zero")
    class Rejected {

        @Test
        @DisplayName("garbage text is zero")
        void garbage() {
            assertEquals(0.0, LegacyImporter.num("not a number"));
            assertEquals(0.0, LegacyImporter.num(""));
        }

        @Test
        @DisplayName("NaN is zero")
        void nan() {
            // Double.parseDouble("NaN") succeeds - this is the case that would otherwise
            // slip through and poison the clan's stored xp.
            assertEquals(0.0, LegacyImporter.num("NaN"));
            assertEquals(0.0, LegacyImporter.num(Double.NaN));
        }

        @Test
        @DisplayName("both infinities are zero")
        void infinity() {
            assertEquals(0.0, LegacyImporter.num("Infinity"));
            assertEquals(0.0, LegacyImporter.num(Double.POSITIVE_INFINITY));
            assertEquals(0.0, LegacyImporter.num(Double.NEGATIVE_INFINITY));
        }

        @Test
        @DisplayName("the result is always finite")
        void alwaysFinite() {
            // Stated as a property, because that is the promise the caller relies on.
            for (Object value : new Object[]{null, "NaN", "-Infinity", "x", "", 5, "5", Double.NaN}) {
                assertTrue(Double.isFinite(LegacyImporter.num(value)),
                        "num(" + value + ") must be finite");
            }
        }
    }
}
