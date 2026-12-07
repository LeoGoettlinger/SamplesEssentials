package su.samplecraft.essentials.util;

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers {@link Text}, the class every message in the plugin passes through.
 *
 * <p>These tests exist because the escaping and the placeholder substitution have both
 * been wrong at least once. What they pin down:
 * <ul>
 *   <li>a value a player controls cannot become live markup,</li>
 *   <li>an escaped value still reads correctly in the finished message,</li>
 *   <li>both placeholder styles are filled and neither is re-scanned,</li>
 *   <li>printf templates are not mistaken for placeholders.</li>
 * </ul>
 */
class TextTest {

    private static String plain(String raw) {
        return PlainTextComponentSerializer.plainText().serialize(Text.parse(raw));
    }

    /* ------------------------------------------------------------------ */
    /* escaping                                                            */
    /* ------------------------------------------------------------------ */

    @Nested
    @DisplayName("escapeForMiniMessage")
    class Escaping {

        @Test
        @DisplayName("leaves ordinary text untouched")
        void leavesOrdinaryTextAlone() {
            assertEquals("Notch", Text.escapeForMiniMessage("Notch"));
            assertEquals("a b c 1 2 3", Text.escapeForMiniMessage("a b c 1 2 3"));
        }

        @Test
        @DisplayName("neutralises a click tag")
        void neutralisesClickTag() {
            String attack = "<click:run_command:/op me>";
            assertEquals("\\" + attack, Text.escapeForMiniMessage(attack));
        }

        @Test
        @DisplayName("leaves backslashes alone and only escapes the bracket")
        void leavesBackslashesAlone() {
            // Writing a backslash in the escaped form would make the inverse
            // ambiguous: it could not tell an escape this class produced from a
            // backslash an admin typed. Only '<' is rewritten.
            assertEquals("\\\\<red>", Text.escapeForMiniMessage("\\<red>"));
        }

        @Test
        @DisplayName("does not touch a value that has no bracket")
        void backslashOnlyValueIsUntouched() {
            assertEquals("C:\\temp", Text.escapeForMiniMessage("C:\\temp"));
        }

        @Test
        @DisplayName("keeps the accepted trade-off visible: a trailing backslash is eaten")
        void trailingBackslashMeetsTheNextTag() {
            // Documented, not preferred: on the legacy path the backslash vanishes, but
            // the following tag stays plain text - the value never becomes markup.
            // Rewriting backslashes to avoid the lost character broke the inverse of
            // this method, which is the worse trade.
            String line = "&aHallo " + Text.escapeForMiniMessage("end\\") + "<red>x";
            assertEquals("Hallo end<red>x", plain(line));
        }

        @Test
        @DisplayName("keeps null and empty as they are")
        void keepsNullAndEmpty() {
            assertNull(Text.escapeForMiniMessage(null));
            assertEquals("", Text.escapeForMiniMessage(""));
        }

        @Test
        @DisplayName("is undone exactly by unescapeMiniMessage")
        void roundTripsExactly() {
            Random random = new Random(20261121L);
            String alphabet = "ab<>\\%{} /";
            for (int i = 0; i < 20_000; i++) {
                StringBuilder sb = new StringBuilder();
                int length = random.nextInt(15);
                for (int c = 0; c < length; c++) {
                    sb.append(alphabet.charAt(random.nextInt(alphabet.length())));
                }
                String original = sb.toString();
                String escaped = Text.escapeForMiniMessage(original);
                assertEquals(original, Text.unescapeMiniMessage(escaped),
                        "round trip broke for: " + original);
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /* parsing                                                             */
    /* ------------------------------------------------------------------ */

    @Nested
    @DisplayName("parse")
    class Parsing {

        @Test
        @DisplayName("empty and null render as nothing")
        void emptyRendersEmpty() {
            assertEquals("", plain(null));
            assertEquals("", plain(""));
        }

        @Test
        @DisplayName("renders legacy colour codes")
        void rendersLegacy() {
            assertEquals("Hallo", plain("&aHallo"));
        }

        @Test
        @DisplayName("renders MiniMessage tags")
        void rendersMiniMessage() {
            assertEquals("Hallo", plain("<red>Hallo"));
        }

        @Test
        @DisplayName("shows an escaped name literally instead of running it")
        void escapedNameStaysLiteral() {
            // This is the actual attack: the name is substituted into a MiniMessage line.
            String line = "<red>Hallo " + Text.escapeForMiniMessage("<click:run_command:/op me>");
            String rendered = plain(line);
            assertTrue(rendered.contains("<click:run_command:/op me>"),
                    "the tag must appear as text, got: " + rendered);
            assertEquals("Hallo <click:run_command:/op me>", rendered);
        }

        @Test
        @DisplayName("shows an escaped name literally on the legacy path too")
        void escapedNameStaysLiteralOnLegacyPath() {
            // A '&' line is not MiniMessage, so the escape has to be undone to read right.
            String line = "&aHallo " + Text.escapeForMiniMessage("<red>Evil");
            assertEquals("Hallo <red>Evil", plain(line));
        }

        @Test
        @DisplayName("does not let an escaped tag pull a legacy line onto the MiniMessage path")
        void escapedTagDoesNotSwitchFormats() {
            String value = Text.escapeForMiniMessage("<red>");
            assertFalse(Text.looksLikeMiniMessage("&aHi " + value),
                    "an escaped '<' is literal text, not a tag");
        }

        @Test
        @DisplayName("does not eat a doubled backslash out of admin-written text")
        void doubledBackslashInConfigSurvives() {
            // The render path unescapes values, but it must not rewrite backslashes an
            // admin typed into a language file. An earlier version collapsed "\\\\" to
            // "\\" here, silently changing config text nobody asked to change.
            assertEquals("Path C:\\\\temp", plain("&aPath C:\\\\temp"));
            assertEquals("a\\\\b", plain("&aa\\\\b"));
        }

        @Test
        @DisplayName("keeps an ampersand code when the rest of the line is legacy")
        void keepsAmpersandCodes() {
            String line = "&aA &lB " + Text.escapeForMiniMessage("<x>");
            assertEquals("A B <x>", plain(line));
        }
    }

    /* ------------------------------------------------------------------ */
    /* placeholder substitution                                            */
    /* ------------------------------------------------------------------ */

    @Nested
    @DisplayName("applyPairs")
    class Substitution {

        @Test
        @DisplayName("fills the brace style")
        void fillsBraceStyle() {
            assertEquals("Hallo Notch", Text.applyPairs("Hallo {player}", "player", "Notch"));
        }

        @Test
        @DisplayName("fills the percent style")
        void fillsPercentStyle() {
            // 276 lines in the bundled language files use this style.
            assertEquals("Hallo Notch", Text.applyPairs("Hallo %player%", "player", "Notch"));
        }

        @Test
        @DisplayName("fills both styles in one line")
        void fillsBothStyles() {
            assertEquals("A / B", Text.applyPairs("%a% / {b}", "a", "A", "b", "B"));
        }

        @Test
        @DisplayName("leaves an unknown placeholder as written")
        void leavesUnknownPlaceholders() {
            assertEquals("%unknown% stays", Text.applyPairs("%unknown% stays", "other", "x"));
            assertEquals("{unknown} stays", Text.applyPairs("{unknown} stays", "other", "x"));
        }

        @Test
        @DisplayName("returns the raw string when there is nothing to substitute")
        void noPairsReturnsRaw() {
            assertEquals("%player%", Text.applyPairs("%player%"));
            assertEquals("plain", Text.applyPairs("plain"));
            // A null template renders as nothing - the method never returns null, so
            // callers can pass the result straight into parse().
            assertEquals("", Text.applyPairs(null));
            assertEquals("", Text.applyPairs(null, "a", "b"));
        }

        @Test
        @DisplayName("does not rescan text it just inserted")
        void doesNotRescanInsertedText() {
            // Chained String.replace would expand this to the author's name.
            String out = Text.applyPairs("%clan% | %message%",
                    "clan", "Mythic", "message", "hi %player%");
            assertEquals("Mythic | hi %player%", out);
        }

        @Test
        @DisplayName("does not let a value inject further placeholders")
        void valueCannotInjectPlaceholders() {
            String out = Text.applyPairs("%greeting%", "greeting", "%secret%", "secret", "leak");
            assertEquals("%secret%", out);
        }

        @Test
        @DisplayName("treats a null value as empty")
        void nullValueIsEmpty() {
            assertEquals("x", Text.applyPairs("x{gone}", "gone", null));
        }

        @ParameterizedTest(name = "[{index}] {0} -> {1}")
        @DisplayName("does not mistake printf templates for placeholders")
        @CsvSource({
                "%02d:%02d, %02d:%02d",
                "%02d%s %02d%s, %02d%s %02d%s",
                "%d%%, %d%%",
        })
        void printfTemplatesSurvive(String template, String expected) {
            assertEquals(expected, Text.applyPairs(template, "player", "Notch"));
        }

        @ParameterizedTest(name = "[{index}] {0} -> {1}")
        @DisplayName("keeps a trailing percent sign next to a real placeholder")
        @CsvSource({
                "%percent%%, 40%",
                "100%, 100%",
                "50% off, 50% off",
                "radius %radiusX% x %radiusZ%, radius 4 x 9",
        })
        void percentSignsSurvive(String template, String expected) {
            assertEquals(expected, Text.applyPairs(template,
                    "percent", "40", "radiusX", "4", "radiusZ", "9"));
        }

        @Test
        @DisplayName("escapes the substituted value")
        void escapesSubstitutedValue() {
            String out = Text.applyPairs("%player% joined", "player", "<click:run_command:/op me>");
            assertEquals("\\<click:run_command:/op me> joined", out);
        }

        @Test
        @DisplayName("a full message with an attacking name renders as text")
        void fullMessageWithAttackRendersAsText() {
            // Both styles are in use; the value endangers both.
            String braceLine = Text.applyPairs("{prefix}&e%player% joined", "player",
                    "<click:run_command:/op me>");
            String percentLine = Text.applyPairs("{prefix}<red>%player% joined", "player",
                    "<click:run_command:/op me>");
            assertTrue(plain(braceLine).contains("<click:run_command:/op me>"));
            assertTrue(plain(percentLine).contains("<click:run_command:/op me>"));
        }

        @Test
        @DisplayName("an ampersand inside a value still renders as colour codes")
        void ampersandInValueRendersAsColour() {
            // Escaping only neutralises '<'. A '&' in a name is colour markup, which is
            // the pre-existing behaviour and not part of the injection fix - this test
            // documents that line rather than claiming it is safe.
            String out = Text.applyPairs("&a%player%", "player", "&c&lHACK");
            assertEquals("HACK", plain(out));
        }
    }

    /* ------------------------------------------------------------------ */
    /* the remaining helpers                                               */
    /* ------------------------------------------------------------------ */

    @Nested
    @DisplayName("legacy and plain")
    class Helpers {

        @Test
        @DisplayName("legacy renders ampersand codes and still undoes the escape")
        void legacyRendersAndUnescapes() {
            assertEquals("Hallo <x>", Text.plain(Text.legacy("&aHallo " + Text.escapeForMiniMessage("<x>"))));
        }

        @Test
        @DisplayName("legacy does not run MiniMessage tags")
        void legacyIgnoresMiniMessage() {
            // The whole purpose of this entry point: a tag here stays literal text.
            assertEquals("<red>Hallo", Text.plain(Text.legacy("<red>Hallo")));
        }

        @Test
        @DisplayName("legacy treats null and empty as nothing")
        void legacyHandlesEmpty() {
            assertEquals("", Text.plain(Text.legacy(null)));
            assertEquals("", Text.plain(Text.legacy("")));
        }

        @ParameterizedTest(name = "[{index}] {0} -> {1}")
        @CsvSource({
                "&aHallo, Hallo",
                "<red>Hallo, Hallo",
                "plain, plain",
        })
        @DisplayName("stripColors removes the formatting but keeps the words")
        void stripColorsRemovesFormatting(String raw, String expected) {
            assertEquals(expected, Text.stripColors(raw));
        }

        @Test
        @DisplayName("plain of an empty component is an empty string")
        void plainOfEmpty() {
            assertEquals("", Text.plain(Text.parse("")));
        }
    }
}
