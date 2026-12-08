package su.samplecraft.essentials.util;

import java.util.function.IntFunction;

/**
 * Evaluates the small arithmetic expressions used by configurable formulas
 * ({@code level_equation} in jobs, {@code level_xp_formula} in level tools).
 *
 * <p>Supported: {@code + - * /}, parentheses, decimal numbers and whitespace anywhere.
 * Nothing else - an unknown character is an error, not something to ignore.
 *
 * <p>This replaces two hand-written copies in the modules. They had drifted apart: one
 * skipped whitespace, the other stripped everything that was not part of the grammar but
 * kept spaces and then choked on them. Since the shipped default formula is written with
 * spaces ({@code 100 + {current_level} * 100}), every server silently fell back to the
 * built-in requirement and the configured formula never took effect.
 *
 * <p>Note what is <em>not</em> rejected here: {@code 1/0} evaluates to infinity and
 * {@code 0/0} to NaN, because that is what IEEE division does and none of these
 * expressions should ever contain a zero divisor. Callers that use the result as an
 * amount or a requirement must check it - see {@link Requirements#isUsable(double)}.
 */
public final class Formula {

    private Formula() {
    }

    /**
     * Evaluates the expression.
     *
     * @throws IllegalArgumentException when the text is not a valid expression
     */
    public static double evaluate(String expression) {
        if (expression == null) {
            throw new IllegalArgumentException("expression is null");
        }
        return new Parser(expression).parse();
    }

    /**
     * The first level in {@code [firstLevel, lastLevel]} whose expression is not a usable
     * number, or {@code -1} when every level is fine.
     *
     * <p>Checking a handful of spot values is not enough. A job equation
     * {@code 100/(<next_level>-37)*5} is finite at 2, 3, 5, 10, 25, 50 and 100 - exactly
     * the sample an author would pick - and divides by zero at 37. A player who reaches
     * that level then stops levelling with nothing in the log to explain it. Every level
     * in the range is checked instead; a few thousand parses once at load time cost
     * nothing next to the bug it prevents.
     *
     * @param renderer   builds the expression for one level
     * @param firstLevel first level to check, inclusive
     * @param lastLevel  last level to check, inclusive
     * @return the first level that fails, or {@code -1}
     */
    public static int firstUnusableLevel(IntFunction<String> renderer, int firstLevel, int lastLevel) {
        if (renderer == null || lastLevel < firstLevel) {
            return -1;
        }
        for (int level = firstLevel; level <= lastLevel; level++) {
            String raw = renderer.apply(level);
            if (raw == null || !Requirements.isUsable(evaluateOrDefault(raw, Double.NaN))) {
                return level;
            }
        }
        return -1;
    }

    /**
     * Evaluates the expression, returning {@code fallback} when it cannot be parsed.
     *
     * <p>The fallback is returned only for a malformed expression. A well-formed one that
     * happens to divide by zero returns infinity or NaN, so callers that need a usable
     * number still have to validate it.
     */
    public static double evaluateOrDefault(String expression, double fallback) {
        try {
            return evaluate(expression);
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    /** Recursive-descent parser over the expression text. */
    private static final class Parser {

        private final String text;
        private int pos = -1;
        private char ch;

        Parser(String text) {
            this.text = text;
        }

        void next() {
            pos++;
            ch = pos < text.length() ? text.charAt(pos) : '\0';
        }

        void skipWhitespace() {
            while (ch != '\0' && Character.isWhitespace(ch)) {
                next();
            }
        }

        double parse() {
            next();
            double value = expression();
            skipWhitespace();
            if (pos < text.length()) {
                throw new IllegalArgumentException(
                        "unexpected '" + ch + "' at " + pos + " in: " + text);
            }
            return value;
        }

        double expression() {
            double value = term();
            for (; ; ) {
                skipWhitespace();
                if (ch == '+') {
                    next();
                    value += term();
                } else if (ch == '-') {
                    next();
                    value -= term();
                } else {
                    return value;
                }
            }
        }

        double term() {
            double value = factor();
            for (; ; ) {
                skipWhitespace();
                if (ch == '*') {
                    next();
                    value *= factor();
                } else if (ch == '/') {
                    next();
                    value /= factor();
                } else {
                    return value;
                }
            }
        }

        double factor() {
            skipWhitespace();
            if (ch == '+' || ch == '-') {
                boolean negative = ch == '-';
                next();
                double value = factor();
                return negative ? -value : value;
            }
            if (ch == '(') {
                next();
                double value = expression();
                skipWhitespace();
                if (ch != ')') {
                    throw new IllegalArgumentException("expected ')' at " + pos + " in: " + text);
                }
                next();
                return value;
            }
            int start = pos;
            while (ch != '\0' && (Character.isDigit(ch) || ch == '.')) {
                next();
            }
            if (start == pos) {
                throw new IllegalArgumentException(
                        "number expected at " + pos + " in: " + text);
            }
            return Double.parseDouble(text.substring(start, pos));
        }
    }
}
