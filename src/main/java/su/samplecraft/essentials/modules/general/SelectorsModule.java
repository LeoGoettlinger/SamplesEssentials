package su.samplecraft.essentials.modules.general;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.event.server.TabCompleteEvent;
import org.bukkit.permissions.PermissionDefault;
import su.samplecraft.essentials.SamplesEssentials;
import su.samplecraft.essentials.module.EssentialsModule;
import su.samplecraft.essentials.util.Text;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Merged from {@code EssentialsXSelectors_v2.1.1.jar} (dogloverpink.EssentialsXTargetSelectors).
 * <p>
 * Lets target selectors ({@code @a}, {@code @p}, {@code @r}, {@code @s} and the
 * bracketed forms like {@code @a[distance=..10]}) be used with commands that only
 * accept player names. The original only expanded selectors for EssentialsX
 * commands, because that is where the server needed it; here the expansion works
 * for <em>any</em> command, which removes the dependency on a standalone jar.
 * <p>
 * Faithful to the original behaviour:
 * <ul>
 *   <li>the selector is resolved with Bukkit's own selector parser, so
 *       {@code @p}, {@code @r} and bracketed filters behave exactly like vanilla,</li>
 *   <li>the command is re-run once per matched player with their name substituted,</li>
 *   <li>per-selector permissions {@code .all}, {@code .closest(} {@code @p}),
 *       {@code .random}, {@code .self} gate which selectors a player may use,</li>
 *   <li>tab completion offers the four selectors,</li>
 *   <li>console commands work through the same path.</li>
 * </ul>
 * Whether a command has its own selector handling is not checked: a command that
 * already understands selectors simply never sees an {@code @}-argument unchanged,
 * so expansion runs first and the result is identical.
 */
public final class SelectorsModule extends EssentialsModule implements Listener {

    /**
     * Command lines currently being dispatched by an expansion. A re-run may
     * itself contain an {@code @} argument (a player name never does, but an
     * argument like a broadcast message can), so the guard is a set instead of
     * a marker appended to the line - that would reach the command as a real
     * argument.
     */
    private final java.util.Set<String> inFlight = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public SelectorsModule(SamplesEssentials plugin) {
        super("general", "selectors", "EssentialsXSelectors_v2.1.1.jar",
                "Target selectors (@a, @p, @r, @s) for commands that only take player names");
    }

    @Override
    protected void onEnable() {
        ensurePermission("samplese.selectors", "Use target selectors", PermissionDefault.TRUE);
        ensurePermission("samplese.selectors.all", "Use the @a selector", PermissionDefault.OP);
        ensurePermission("samplese.selectors.closest", "Use the @p selector", PermissionDefault.TRUE);
        ensurePermission("samplese.selectors.random", "Use the @r selector", PermissionDefault.TRUE);
        ensurePermission("samplese.selectors.self", "Use the @s selector", PermissionDefault.TRUE);
        ensureDefaultFile("config.yml");
        reloadConfig();
        listen(this);
        onDisableHook(this::unbindCommands);
    }

    /* ------------------------------------------------------------------ */
    /* expansion                                                          */
    /* ------------------------------------------------------------------ */

    private boolean allowed(CommandSender sender, String selector) {
        if (!cfgBool("enabled", true)) {
            return false;
        }
        if (!sender.hasPermission("samplese.selectors")) {
            return false;
        }
        String lower = selector.toLowerCase(Locale.ROOT);
        if (lower.startsWith("@a")) {
            return sender.hasPermission("samplese.selectors.all");
        }
        if (lower.startsWith("@e")) {
            // entity-only selectors cannot be expressed as a player name
            return false;
        }
        if (lower.startsWith("@p")) {
            return sender.hasPermission("samplese.selectors.closest");
        }
        if (lower.startsWith("@r")) {
            return sender.hasPermission("samplese.selectors.random");
        }
        if (lower.startsWith("@s")) {
            return sender.hasPermission("samplese.selectors.self");
        }
        return false;
    }

    /**
     * Expands the <em>last</em> selector argument of a command line.
     *
     * @return the resolved player names, or {@code null} when the line has no
     *         selector or the sender may not use it
     */
    private List<Player> resolve(CommandSender sender, String selector) {
        try {
            List<Player> players = new ArrayList<>();
            for (Entity entity : org.bukkit.Bukkit.selectEntities(sender, selector)) {
                if (entity instanceof Player player) {
                    players.add(player);
                }
            }
            return players;
        } catch (IllegalArgumentException e) {
            Throwable cause = e.getCause();
            sender.sendMessage(Text.parse(msg("invalid-selector",
                    "error", cause == null ? e.getMessage() : String.valueOf(cause.getMessage()))));
            return null;
        }
    }

    /**
     * Runs {@code line} once per player matched by {@code selector}.
     *
     * @return {@code true} when the line was handled (and must not run again)
     */
    private boolean expand(CommandSender sender, String line) {
        if (inFlight.contains(senderKey(sender) + "|" + line)) {
            return false;
        }
        String[] args = line.trim().split("\\s+");
        int index = -1;
        for (int i = 0; i < args.length; i++) {
            if (args[i].startsWith("@")) {
                index = i;
            }
        }
        if (index < 0) {
            return false;
        }
        String selector = args[index];
        if (!allowed(sender, selector)) {
            if (cfgBool("deny-message", true) && !sender.hasPermission("samplese.selectors")) {
                sender.sendMessage(Text.parse(msg("no-permission")));
            }
            return false;
        }
        List<Player> players = resolve(sender, selector);
        if (players == null) {
            return true;
        }
        if (players.isEmpty()) {
            sender.sendMessage(Text.parse(msg("no-targets", "selector", selector)));
            return true;
        }
        int limit = Math.max(1, cfgInt("max-targets", 100));
        if (players.size() > limit) {
            sender.sendMessage(Text.parse(msg("too-many-targets",
                    "count", String.valueOf(players.size()), "limit", String.valueOf(limit))));
            return true;
        }
        if (cfgBool("announce-expansion", true) && players.size() > 1) {
            sender.sendMessage(Text.parse(msg("expanded",
                    "count", String.valueOf(players.size()), "selector", selector)));
        }
        for (Player target : players) {
            String[] copy = args.clone();
            copy[index] = target.getName();
            String commandLine = String.join(" ", copy);
            inFlight.add(senderKey(sender) + "|" + commandLine);
            try {
                dispatch(sender, commandLine);
            } finally {
                inFlight.remove(senderKey(sender) + "|" + commandLine);
            }
        }
        return true;
    }

    private String senderKey(CommandSender sender) {
        return sender instanceof Player player ? player.getUniqueId().toString() : "console";
    }

    private void dispatch(CommandSender sender, String line) {
        if (sender instanceof Player player) {
            player.performCommand(line);
        } else {
            plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(), line);
        }
    }

    /* ------------------------------------------------------------------ */
    /* listeners                                                          */
    /* ------------------------------------------------------------------ */

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onPlayerCommand(PlayerCommandPreprocessEvent event) {
        String line = event.getMessage();
        if (line.startsWith("/")) {
            line = line.substring(1);
        }
        if (expand(event.getPlayer(), line)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onConsoleCommand(ServerCommandEvent event) {
        if (expand(event.getSender(), event.getCommand())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onTabComplete(TabCompleteEvent event) {
        if (!cfgBool("tab-completion", true)) {
            return;
        }
        List<String> completions = event.getCompletions();
        if (!completions.contains("*") && !completions.contains("**")) {
            return;
        }
        boolean player = event.getSender() instanceof Player;
        boolean changed = completions.remove("*") | completions.remove("**");
        if (!changed) {
            return;
        }
        List<String> additions = new ArrayList<>();
        additions.add("@a");
        additions.add("@p");
        additions.add("@r");
        if (player) {
            additions.add("@s");
        }
        additions.add("@a[");
        additions.add("@p[");
        additions.add("@r[");
        if (player) {
            additions.add("@s[");
        }
        completions.addAll(additions);
        event.setCompletions(completions);
    }
}
