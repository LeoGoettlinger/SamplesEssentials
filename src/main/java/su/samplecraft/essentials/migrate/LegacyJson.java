package su.samplecraft.essentials.migrate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Minimal strict JSON reader for the legacy SQLite JSON columns. */
final class LegacyJson {

    private LegacyJson() {
    }

    static Map<String, Object> object(String input) {
        if (input == null || input.isBlank()) {
            throw new IllegalArgumentException("JSON is missing");
        }
        Parser parser = new Parser(input);
        return parser.document();
    }

    private static final class Parser {
        private final String input;
        private int position;

        private Parser(String input) {
            this.input = input;
        }

        private Map<String, Object> document() {
            skipWhitespace();
            Map<String, Object> result = object();
            skipWhitespace();
            if (position != input.length()) {
                throw error("trailing content");
            }
            return result;
        }

        private Map<String, Object> object() {
            expect('{');
            skipWhitespace();
            Map<String, Object> result = new LinkedHashMap<>();
            if (consume('}')) {
                return result;
            }
            while (true) {
                skipWhitespace();
                if (position >= input.length() || input.charAt(position) != '"') {
                    throw error("expected an object key");
                }
                String key = string();
                skipWhitespace();
                expect(':');
                skipWhitespace();
                Object value = value();
                if (result.containsKey(key)) {
                    throw error("duplicate object key");
                }
                result.put(key, value);
                skipWhitespace();
                if (consume('}')) {
                    return result;
                }
                expect(',');
            }
        }

        private List<Object> array() {
            expect('[');
            skipWhitespace();
            List<Object> result = new ArrayList<>();
            if (consume(']')) {
                return result;
            }
            while (true) {
                result.add(value());
                skipWhitespace();
                if (consume(']')) {
                    return result;
                }
                expect(',');
                skipWhitespace();
            }
        }

        private Object value() {
            skipWhitespace();
            if (position >= input.length()) {
                throw error("expected a value");
            }
            return switch (input.charAt(position)) {
                case '{' -> object();
                case '[' -> array();
                case '"' -> string();
                case 't' -> literal("true", Boolean.TRUE);
                case 'f' -> literal("false", Boolean.FALSE);
                case 'n' -> literal("null", null);
                default -> number();
            };
        }

        private String string() {
            expect('"');
            StringBuilder result = new StringBuilder();
            while (position < input.length()) {
                char current = input.charAt(position++);
                if (current == '"') {
                    return result.toString();
                }
                if (current == '\\') {
                    if (position >= input.length()) {
                        throw error("unterminated escape");
                    }
                    char escaped = input.charAt(position++);
                    switch (escaped) {
                        case '"', '\\', '/' -> result.append(escaped);
                        case 'b' -> result.append('\b');
                        case 'f' -> result.append('\f');
                        case 'n' -> result.append('\n');
                        case 'r' -> result.append('\r');
                        case 't' -> result.append('\t');
                        case 'u' -> result.append(unicode());
                        default -> throw error("invalid escape");
                    }
                } else {
                    if (current < 0x20) {
                        throw error("control character in string");
                    }
                    result.append(current);
                }
            }
            throw error("unterminated string");
        }

        private char unicode() {
            if (position + 4 > input.length()) {
                throw error("short unicode escape");
            }
            int value = 0;
            for (int i = 0; i < 4; i++) {
                int digit = Character.digit(input.charAt(position++), 16);
                if (digit < 0) {
                    throw error("invalid unicode escape");
                }
                value = value * 16 + digit;
            }
            return (char) value;
        }

        private BigDecimal number() {
            int start = position;
            if (consume('-')) {
                // sign consumed
            }
            if (position >= input.length()) {
                throw error("incomplete number");
            }
            if (input.charAt(position) == '0') {
                position++;
            } else if (input.charAt(position) >= '1' && input.charAt(position) <= '9') {
                while (position < input.length() && isDigit(input.charAt(position))) {
                    position++;
                }
            } else {
                throw error("invalid number");
            }
            if (consume('.')) {
                digits(true);
            }
            if (position < input.length()
                    && (input.charAt(position) == 'e' || input.charAt(position) == 'E')) {
                position++;
                if (position < input.length()
                        && (input.charAt(position) == '+' || input.charAt(position) == '-')) {
                    position++;
                }
                digits(true);
            }
            try {
                return new BigDecimal(input.substring(start, position));
            } catch (NumberFormatException e) {
                throw error("invalid number");
            }
        }

        private void digits(boolean requireOne) {
            int start = position;
            while (position < input.length() && isDigit(input.charAt(position))) {
                position++;
            }
            if (requireOne && start == position) {
                throw error("expected digits");
            }
        }

        private Object literal(String text, Object value) {
            if (!input.startsWith(text, position)) {
                throw error("invalid literal");
            }
            position += text.length();
            return value;
        }

        private void expect(char expected) {
            if (position >= input.length() || input.charAt(position) != expected) {
                throw error("expected '" + expected + "'");
            }
            position++;
        }

        private boolean consume(char expected) {
            if (position < input.length() && input.charAt(position) == expected) {
                position++;
                return true;
            }
            return false;
        }

        private void skipWhitespace() {
            while (position < input.length()) {
                char current = input.charAt(position);
                if (current != ' ' && current != '\t' && current != '\r' && current != '\n') {
                    return;
                }
                position++;
            }
        }

        private static boolean isDigit(char value) {
            return value >= '0' && value <= '9';
        }

        private IllegalArgumentException error(String message) {
            return new IllegalArgumentException(message + " at character " + position);
        }
    }
}
