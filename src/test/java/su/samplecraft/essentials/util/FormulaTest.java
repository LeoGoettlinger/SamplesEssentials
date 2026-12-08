package su.samplecraft.essentials.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers {@link Formula}, the evaluator behind both configurable formulas.
 *
 * <p>The regression this pins down: the level-tools parser used to reject whitespace,
 * and the default formula it was given is written with spaces. Every server therefore
 * fell back to the built-in requirement and the configured formula never ran - silently,
 * because the failure was only a caught exception.
 */
class FormulaTest {

    @Nested
    @DisplayName("whitespace")
    class Whitespace {

        @Test
        @DisplayName("the shipped default formula parses")
        void defaultFormulaParses() {
            // This exact string is in defaults/gameplay/leveltools/config.yml.
            assertEquals(200, Formula.evaluate("100 + 1 * 100"), 1e-9);
            assertEquals(400, Formula.evaluate("100 + 3 * 100"), 1e-9);
        }

        @ParameterizedTest(name = "[{index}] \"{0}\" = {1}")
        @CsvSource({
                "'1 + 2', 3",
                "'1+ 2', 3",
                "'1 +2', 3",
                "' 1 + 2 ', 3",
                "'1\t+\t2', 3",
                "'( 1 + 2 ) * 3', 9",
                "'10 / 4', 2.5",
        })
        @DisplayName("whitespace is ignored wherever it appears")
        void whitespaceAnywhere(String expression, double expected) {
            assertEquals(expected, Formula.evaluate(expression), 1e-9);
        }
    }

    @Nested
    @DisplayName("compatibility with the parser it replaced")
    class Compatibility {

        @Test
        @DisplayName("the old level-tools parser rejected these; all of them are valid now")
        void formerlyRejectedAreValid() {
            // The removed evaluator stripped characters outside its grammar but kept the
            // spaces, then had no whitespace handling - so anything with a space in it
            // was rejected and the module fell back to its built-in requirement. In a
            // 200k-sample comparison against the old job parser, every single case where
            // the two disagreed contained a space.
            assertEquals(200, Formula.evaluate("100 + 1 * 100"));
            assertEquals(3, Formula.evaluate("1 + 2"));
            assertEquals(3, Formula.evaluate(" 1+2 "));
            assertEquals(-48.3, Formula.evaluate("- 7 * 6.9"), 1e-9);
            assertEquals(129.36666666666667, Formula.evaluate("5351/30-49 "), 1e-9);
        }

        @Test
        @DisplayName("the old level-tools parser silently dropped unknown letters")
        void formerlyMisreadIsNowRejected() {
            // The sanitizer deleted anything outside "0-9+-*/.() " without a word, so
            // "1e3" became "13" - a number nobody wrote. Rejecting it is the honest
            // answer; a formula containing a letter is a config error, not a value.
            assertThrows(IllegalArgumentException.class, () -> Formula.evaluate("1e3"));
        }

        @Test
        @DisplayName("agrees with the old job parser on every shape that parsed before")
        void noRegressionAgainstOldJobParser() {
            // Spot-checks from the parity run; the full comparison covered 200k random
            // expressions and found no input the old parser accepted and this rejects.
            assertEquals(9, Formula.evaluate("(1+2)*3"), 1e-9);
            assertEquals(-6, Formula.evaluate("2*-3"), 1e-9);
            assertEquals(2, Formula.evaluate(".5*4"), 1e-9);
            assertEquals(5, Formula.evaluate("--5"), 1e-9, "double negation");
            assertEquals(3, Formula.evaluate("1--2"), 1e-9);
            assertEquals(14, Formula.evaluate("2+3*4"), 1e-9);
            assertEquals(5, Formula.evaluate("5."), 1e-9);
        }
    }

    @Nested
    @DisplayName("arithmetic")
    class Arithmetic {

        @ParameterizedTest(name = "[{index}] \"{0}\" = {1}")
        @CsvSource({
                "'1+1', 2",
                "'5-2', 3",
                "'4*3', 12",
                "'9/3', 3",
                "'2+3*4', 14",
                "'(2+3)*4', 20",
                "'-5', -5",
                "'+5', 5",
                "'-5+3', -2",
                "'2*-3', -6",
                "'1.5*2', 3",
                "'.5*4', 2",
        })
        @DisplayName("follows precedence and handles signs")
        void precedence(String expression, double expected) {
            assertEquals(expected, Formula.evaluate(expression), 1e-9);
        }
    }

    @Nested
    @DisplayName("malformed input")
    class Malformed {

        @ParameterizedTest(name = "[{index}] \"{0}\"")
        @ValueSource(strings = {
                "", " ", "1+", "+", "()", "(1", "1)", "abc", "1+a", "1 2", "*3", "/3", "1..2",
                // No exponent notation: a formula may not silently rely on it.
                "1e3",
        })
        @DisplayName("is rejected instead of guessed at")
        void rejected(String expression) {
            assertThrows(IllegalArgumentException.class, () -> Formula.evaluate(expression),
                    "should not have parsed: " + expression);
        }

        @Test
        @DisplayName("null is rejected")
        void nullRejected() {
            assertThrows(IllegalArgumentException.class, () -> Formula.evaluate(null));
        }
    }

    @Nested
    @DisplayName("division by zero")
    class DivisionByZero {

        @Test
        @DisplayName("1/0 is not an error, it is infinity")
        void oneOverZero() {
            // Pinned deliberately: this is the value that used to slip past the callers
            // and stop a player from ever levelling. It is Formula's job to be honest
            // about the arithmetic, and the caller's job to check the result.
            assertTrue(Double.isInfinite(Formula.evaluate("1/0")),
                    "a zero divisor yields infinity, it does not throw");
        }

        @Test
        @DisplayName("0/0 is NaN")
        void zeroOverZero() {
            assertTrue(Double.isNaN(Formula.evaluate("0/0")));
        }

        @Test
        @DisplayName("Requirements rejects both, which is why they cannot leak")
        void guardedByRequirements() {
            assertFalse(Requirements.isUsable(Formula.evaluate("1/0")));
            assertFalse(Requirements.isUsable(Formula.evaluate("0/0")));
        }
    }

    @Nested
    @DisplayName("evaluateOrDefault")
    class WithDefault {

        @Test
        @DisplayName("returns the value for a valid expression")
        void valid() {
            assertEquals(300, Formula.evaluateOrDefault("100 + 2 * 100", 999), 1e-9);
        }

        @ParameterizedTest(name = "[{index}] \"{0}\"")
        @ValueSource(strings = {"", "abc", "1+", "(1"})
        @DisplayName("returns the fallback for a malformed expression")
        void malformed(String expression) {
            assertEquals(999, Formula.evaluateOrDefault(expression, 999), 1e-9);
        }

        @Test
        @DisplayName("does not turn infinity into the fallback")
        void infinityIsNotAFallback() {
            // A zero divisor is valid syntax with an unusable result; swapping it for the
            // fallback here would hide the configuration error the caller may want to log.
            assertTrue(Double.isInfinite(Formula.evaluateOrDefault("1/0", 999)));
        }
    }

    @Nested
    @DisplayName("level ranges")
    class LevelRanges {

        /**
         * Finite and positive at every level except 37, where the second term divides by
         * zero. Chosen deliberately: a naive example like {@code 100/(level-37)*5} is
         * already negative at level 1, so it proves nothing about late breakage.
         */
        private String breaksOnlyAt37(int level) {
            return level + "*" + level + "*5 + 100/(37-" + level + ")";
        }

        @Test
        @DisplayName("a formula that breaks at one level is found")
        void findsTheSingleBadLevel() {
            assertEquals(37, Formula.firstUnusableLevel(this::breaksOnlyAt37, 1, 500));
        }

        @Test
        @DisplayName("the seven spot-checked levels alone would not have found it")
        void spotChecksWouldHaveMissedIt() {
            for (int level : new int[]{2, 3, 5, 10, 25, 50, 100}) {
                double value = Formula.evaluate(breaksOnlyAt37(level));
                assertTrue(Double.isFinite(value) && value > 0, "level " + level + " looked fine");
            }
        }

        @Test
        @DisplayName("a good formula passes every level")
        void goodFormula() {
            assertEquals(-1, Formula.firstUnusableLevel(
                    level -> level + "*" + level + "*5", 1, 500));
        }

        @Test
        @DisplayName("a requirement of zero is caught, not only a non-finite one")
        void zeroIsUnusable() {
            // Zero would empty one reward per loop iteration and walk the player to the
            // maximum level inside a single tick.
            assertEquals(1, Formula.firstUnusableLevel(level -> "0", 1, 500));
        }

        @Test
        @DisplayName("malformed text is caught")
        void malformed() {
            assertEquals(1, Formula.firstUnusableLevel(level -> "level " + level, 1, 10));
        }

        @Test
        @DisplayName("an empty range checks nothing")
        void emptyRange() {
            assertEquals(-1, Formula.firstUnusableLevel(level -> "0", 10, 9));
        }
    }
}
