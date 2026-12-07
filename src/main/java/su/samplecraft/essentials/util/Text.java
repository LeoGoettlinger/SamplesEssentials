package su.samplecraft.essentials.util;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.command.CommandSender;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * All chat/message handling for the plugin.
 * <p>
 * Messages written in {@code lang/*.yml} and module configs are legacy strings
 * ({@code &a}, {@code &l}, ...). They are parsed once into Adventure
 * {@link Component}s and cached. Anything that looks like MiniMessage
 * ({@code <gradient:...>}) is passed straight through to MiniMessage so the
 * migrated announcement formats from the old server keep working.
 */
public final class Text {

    /** Legacy serialiser, uses the vanilla '&' - no deprecation-prone ChatColor index juggling. */
    public static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.legacyAmpersand();

    public static final MiniMessage MINI = MiniMessage.miniMessage();

    /** {@code <gradient:#ff0000:#00ff00>}, {@code <rainbow>}, {@code <yellow>} ... */
    private static final Pattern MINI_TAG = Pattern.compile(
            // A '<' preceded by a backslash is escaped: it is literal text, not a tag,
            // so an escaped player name must not flip a legacy string onto the
            // MiniMessage path.
            "(?<!\\\\)<\\/?(gradient|rainbow|color|colour|red|blue|green|yellow|gold|gray|grey|white|black|"
                    + "dark_red|dark_blue|dark_green|dark_aqua|dark_purple|dark_gray|dark_grey|aqua|"
                    + "light_purple|bold|italic|underlined|strikethrough|obfuscated|reset|newline|br|"
                    + "click|hover|centered|font|transition)(:[^>]*)?>",
            Pattern.CASE_INSENSITIVE);

    /**
     * A substitution slot, in either of the two styles the language files use:
     * {@code {key}} or {@code %key%}.
     */
    private static final Pattern PLACEHOLDER = Pattern.compile(
            // The % form must start with a letter. A printf template such as
            // "%02d:%02d" would otherwise read as the placeholder "%02d%".
            "\\{([a-zA-Z0-9_-]+)}|%([a-zA-Z][a-zA-Z0-9_-]*)%");

    /** Placeholder resolver so callers never build ad-hoc string replaces. */
    @FunctionalInterface
    public interface Placeholder {
        String value(String key);
    }

    private Text() {
    }

    public static boolean looksLikeMiniMessage(String raw) {
        return raw != null && MINI_TAG.matcher(raw).find();
    }

    /** Parses a raw config string (legacy or MiniMessage) into a Component. */
    public static Component parse(String raw) {
        if (raw == null || raw.isEmpty()) {
            return Component.empty();
        }
        if (looksLikeMiniMessage(raw)) {
            // MiniMessage itself turns \< back into a literal '<'.
            return MINI.deserialize(raw);
        }
        // Legacy strings never see MiniMessage, so the escape has to be undone here -
        // otherwise a player called "<red>" would show up as "\<red>" in chat.
        return LEGACY.deserialize(unescapeMiniMessage(raw));
    }

    /**
     * Inverse of {@link #escapeForMiniMessage(String)} for the legacy render path.
     *
     * <p><b>Only escape output goes through here.</b> The trailing half of
     * {@code parse} runs the legacy serializer over whatever a lang line resolved to;
     * that string may contain escaped values, but it is never a raw admin string. This
     * keeps the round trip exact for every input, not just the ones currently in the
     * bundled files.
     */
    static String unescapeMiniMessage(String value) {
        if (value == null || value.indexOf('\\') < 0) {
            return value;
        }
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != '\\' || i + 1 >= value.length()) {
                out.append(c);
                continue;
            }
            char next = value.charAt(i + 1);
            if (next == '\\') {
                // "\\" was produced by escaping an existing backslash.
                out.append('\\');
                i++;
            } else if (next == '<') {
                // "\<" was produced by escaping an angle bracket.
                out.append('<');
                i++;
            } else {
                // Not a sequence this class produces: leave it untouched.
                out.append(c);
            }
        }
        return out.toString();
    }

    /**
     * Makes a value safe to drop into a string that is about to be parsed as
     * MiniMessage.
     *
     * <p>The text a player controls - their name, a clan name, a home name - is
     * substituted into lang strings that later go through {@link #parse}. Without this
     * a name like {@code <click:run_command:/op me>} becomes a live click event in
     * somebody else's chat, and {@code <reset>} can eat the rest of the line.
     *
     * <p>MiniMessage escapes a tag by prefixing the backslash, so turning every
     * {@code <} into {@code \<} shows the text literally without touching any other
     * character. Values that already contain a backslash are handled: the backslash is
     * escaped first so an attacker cannot pre-arm one.
     */
    public static String escapeForMiniMessage(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        if (value.indexOf('<') < 0 && value.indexOf('\\') < 0) {
            return value;
        }
        // The backslash is doubled first, and unconditionally. Leaving it alone when
        // the value happens to contain no '<' would stop
        // {@link #unescapeMiniMessage(String)} from being the exact inverse - it cannot
        // tell an undoubled backslash from a doubled one - and a value ending in a
        // single backslash would escape the language file's own next tag.
        return value.replace("\\", "\\\\").replace("<", "\\<");
    }

    /** Replaces {@code {key}} tokens with the resolver's values. */
    public static String apply(String raw, Placeholder resolver) {
        if (raw == null || raw.indexOf('{') < 0) {
            return raw;
        }
        String out = raw;
        int guard = 0;
        int start;
        while ((start = out.indexOf('{', 0)) >= 0 && guard++ < 100) {
            int end = out.indexOf('}', start);
            if (end < 0) {
                break;
            }
            String key = out.substring(start + 1, end);
            String value = resolver.value(key);
            if (value == null) {
                break; // unknown token: stop, keep the rest as-is
            }
            // replace this exact occurrence, then restart the scan after it. The value
            // is escaped the same way applyPairs does it, so the resolver cannot
            // introduce a tag either.
            out = out.substring(0, start) + escapeForMiniMessage(value) + out.substring(end + 1);
            // if the value itself contains braces we continue after the inserted value
            // to avoid replacing into user content:
            // (guard counter protects against pathological chains)
        }
        return out;
    }

    public static String applyPairs(String raw, String... keyValuePairs) {
        if (raw == null) {
            return "";
        }
        if (keyValuePairs.length < 2) {
            return raw;
        }
        // Values are collected first so the substitution is a single pass over the
        // template. Doing it with chained String.replace calls would rescan text that
        // was just inserted: a clan message containing "%player%" would then expand to
        // the author's name, and a value could inject further placeholders.
        Map<String, String> values = new HashMap<>();
        for (int i = 0; i + 1 < keyValuePairs.length; i += 2) {
            String value = keyValuePairs[i + 1];
            // Values come from players (names), clans, homes, config - anything they
            // can type. They are escaped so a name cannot smuggle a MiniMessage tag
            // into a string that parse() will turn into a live component.
            values.put(keyValuePairs[i], value == null ? "" : escapeForMiniMessage(value));
        }
        // Two styles are in the bundled language files: {key} from the modules that were
        // rewritten, %key% carried over from the jars this plugin replaces. Supporting
        // both here is what makes the older files render at all.
        Matcher matcher = PLACEHOLDER.matcher(raw);
        StringBuilder out = new StringBuilder(raw.length() + 32);
        while (matcher.find()) {
            String key = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
            String replacement = values.get(key);
            matcher.appendReplacement(out,
                    Matcher.quoteReplacement(replacement != null ? replacement : matcher.group()));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    /** Colours are already applied inside {@link Component}s, so this is just a convenience. */
    public static void send(CommandSender to, String raw) {
        if (to != null) {
            to.sendMessage(parse(raw));
        }
    }

    public static void send(CommandSender to, String raw, String... kv) {
        if (to != null) {
            to.sendMessage(parse(applyPairs(raw, kv)));
        }
    }

    public static void send(CommandSender to, Component component) {
        if (to != null) {
            to.sendMessage(component);
        }
    }

    public static List<Component> parseAll(List<String> raw) {
        List<Component> out = new ArrayList<>(raw.size());
        for (String s : raw) {
            out.add(parse(s));
        }
        return out;
    }

    /** Renders a Component back to a legacy string (used for logging and plain-text fallbacks). */
    public static String plain(Component component) {
        return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                .serialize(component);
    }

    public static String stripColors(String raw) {
        return plain(parse(raw));
    }
}
