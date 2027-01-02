package su.samplecraft.essentials.modules.economy;

import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import su.samplecraft.essentials.util.Money;
import su.samplecraft.essentials.util.Items;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.jetbrains.annotations.NotNull;
import su.samplecraft.essentials.SamplesEssentials;
import su.samplecraft.essentials.config.ModuleStorage;
import su.samplecraft.essentials.module.EssentialsModule;
import su.samplecraft.essentials.util.Text;

import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Merged from {@code CrazyAuctions-1.7.0.jar} (com.badbones69.crazyauctions).
 * <p>
 * Both market types of the original are ported:
 * <ul>
 *   <li>{@code SELL} listings — {@code /ca sell <price>} while holding an item stores it
 *       for {@code Sell-Time} (default 2d), sellers can cancel ({@code /ca listed}) and
 *       buyers purchase with one click ({@code /ca view}),</li>
 *   <li>{@code BID} listings — {@code /ca bid <start-price>} starts a timed auction for
 *       {@code Bid-Time} (default 2m30s); {@code /ca view} shows the current bid,
 *       clicking bids the next increment; the highest bidder wins when the bid time ends
 *       and claims the item within {@code Bid-Winner-Time},</li>
 *   <li>expired / cancelled listings ({@code /ca expired|collect}), the original
 *       {@code force_end_all} admin command, minimum/maximum prices and the
 *       damaged-item rule,</li>
 *   <li>GUI lore templates from the original {@code GUISettings}.</li>
 * </ul>
 * <p>The original category GUI, item blacklist, macro-dupe patch, per-listing
 * permission limits and absolute {@code Full-Expire-Time} lifecycle remain unported.
 * {@code /samplese import} converts the legacy {@code Items} and
 * {@code OutOfTime/Cancelled} records without replaying the old {@code Full-Time}
 * deletion scheduler. Unmapped metadata is archived under
 * {@code legacy-import.crazyauctions.metadata}; it has no runtime equivalent here.</p>
 * Data lives in {@code economy/auction/data/auctions.yml} (Base64 item stacks, like
 * the original data.yml {@code Items.<id>.Item} layout).
 */
public final class AuctionModule extends EssentialsModule implements Listener {

    private enum Type { SELL, BID }

    private static final class Listing {
        UUID id;
        Type type;
        UUID seller;
        String sellerName;
        ItemStack item;
        double price;
        double highestBid;
        UUID highestBidder;
        String highestBidderName;
        long listed;
        long expires;
        long claimDeadline;

        Listing copy() {
            Listing copy = new Listing();
            copy.id = id;
            copy.type = type;
            copy.seller = seller;
            copy.sellerName = sellerName;
            copy.item = item == null ? null : item.clone();
            copy.price = price;
            copy.highestBid = highestBid;
            copy.highestBidder = highestBidder;
            copy.highestBidderName = highestBidderName;
            copy.listed = listed;
            copy.expires = expires;
            copy.claimDeadline = claimDeadline;
            return copy;
        }
    }

    private final Map<UUID, Listing> listings = new ConcurrentHashMap<>();
    /** expired/cancelled listings waiting for collection: owner -> listings */
    private final Map<UUID, List<Listing>> expired = new ConcurrentHashMap<>();
    /** players with an open auction inventory -> listing ids in slot order */
    private final Map<UUID, List<UUID>> openMenus = new ConcurrentHashMap<>();
    private final Map<UUID, String> openModes = new ConcurrentHashMap<>();
    /** Raw YAML keys which could not be decoded; save() must leave them untouched. */
    private final Set<String> unreadableListings = ConcurrentHashMap.newKeySet();
    private final Set<String> unreadableExpiredOwners = ConcurrentHashMap.newKeySet();

    private ModuleStorage storage;

    public AuctionModule(SamplesEssentials plugin) {
        super("economy", "auction", "CrazyAuctions-1.7.0.jar", "Auction house with selling, bidding, expired items and categories");
    }

    @Override
    protected void onEnable() {
        ensurePermission("samplese.auction", "Use the auction house", org.bukkit.permissions.PermissionDefault.TRUE);
        ensurePermission("samplese.auction.admin", "Administer the auction house", org.bukkit.permissions.PermissionDefault.OP);
        ensurePermission("samplese.auction.selling", "Create sell listings", org.bukkit.permissions.PermissionDefault.TRUE);
        ensurePermission("samplese.auction.bidding", "Create bid listings and bid", org.bukkit.permissions.PermissionDefault.TRUE);
        storage = new ModuleStorage(plugin, getDataFolder(), "auctions.yml");
        load();
        command("ca", new AuctionCommand());
        command("auction", new AuctionCommand());
        command("crazyauctions", new AuctionCommand());
        onDisableHook(() -> {
            unbindCommands();
            save();
            // Menu bookkeeping is per-view state. disable() closes the views, so these
            // entries point at inventories nobody can see any more - and without this
            // they piled up a little on every /samplese reload.
            openModes.clear();
            openMenus.clear();
        });
        listen(this);
        syncRepeat(1200L, 1200L, this::expireListings);
    }

    /* ------------------------------------------------------------------ */
    /* storage                                                            */
    /* ------------------------------------------------------------------ */

    private void load() {
        var section = storage.yaml().getConfigurationSection("items");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                try {
                    Listing listing = new Listing();
                    listing.id = UUID.fromString(key);
                    String path = "items." + key;
                    listing.type = Type.valueOf(storage.yaml().getString(path + ".type", "SELL"));
                    listing.seller = UUID.fromString(storage.yaml().getString(path + ".seller", key));
                    listing.sellerName = storage.yaml().getString(path + ".seller-name", "?");
                    Object encoded = storage.yaml().get(path + ".item");
                    if (!(encoded instanceof String base64)) {
                        throw new IllegalArgumentException("missing or non-string item data");
                    }
                    listing.item = ItemStack.deserializeBytes(Base64.getDecoder().decode(base64));
                    if (listing.item == null) {
                        throw new IllegalArgumentException("item data did not decode to an item");
                    }
                    Double price = storedAmount(storage.yaml().get(path + ".price"), false);
                    if (price == null) {
                        throw new IllegalArgumentException("invalid price");
                    }
                    listing.price = price;
                    String bidder = storage.yaml().getString(path + ".highest-bidder");
                    listing.highestBidder = bidder == null ? null : UUID.fromString(bidder);
                    listing.highestBidderName = storage.yaml().getString(path + ".highest-bidder-name");
                    Object highestBid = storage.yaml().get(path + ".highest-bid");
                    Double bid = highestBid == null ? 0.0 : storedAmount(highestBid, true);
                    if (bid == null) {
                        throw new IllegalArgumentException("invalid highest bid");
                    }
                    listing.highestBid = bid;
                    Long listed = storedTimestamp(storage.yaml().get(path + ".listed"));
                    Long expires = storedTimestamp(storage.yaml().get(path + ".expires"));
                    if (listed == null || expires == null) {
                        throw new IllegalArgumentException("invalid listing timestamps");
                    }
                    listing.listed = listed;
                    listing.expires = expires;
                    Object claimDeadline = storage.yaml().get(path + ".claim-deadline");
                    Long deadline = claimDeadline == null ? 0L : storedTimestamp(claimDeadline);
                    if (deadline == null) {
                        throw new IllegalArgumentException("invalid claim deadline");
                    }
                    listing.claimDeadline = deadline;
                    listings.put(listing.id, listing);
                } catch (Exception e) {
                    // A later save rebuilds these sections. Keep the raw entry so a
                    // corrupt item cannot silently become a deleted item.
                    unreadableListings.add(key);
                    plugin.getLogger().warning("Auction: preserving unreadable listing '" + key + "': " + e);
                }
            }
        }
        // This must not depend on items existing: expired items are stored separately.
        var expiredSection = storage.yaml().getConfigurationSection("expired");
        if (expiredSection != null) {
            for (String ownerKey : expiredSection.getKeys(false)) {
                try {
                    UUID owner = UUID.fromString(ownerKey);
                    Object raw = storage.yaml().get("expired." + ownerKey);
                    if (!(raw instanceof List<?> values)) {
                        throw new IllegalArgumentException("expired entries are not a list");
                    }
                    List<Listing> list = new ArrayList<>();
                    for (Object value : values) {
                        if (!(value instanceof String encoded)) {
                            throw new IllegalArgumentException("non-string expired item data");
                        }
                        Listing listing = new Listing();
                        listing.id = UUID.randomUUID();
                        listing.seller = owner;
                        listing.item = ItemStack.deserializeBytes(Base64.getDecoder().decode(encoded));
                        if (listing.item == null) {
                            throw new IllegalArgumentException("expired item data did not decode");
                        }
                        listing.type = Type.SELL;
                        list.add(listing);
                    }
                    expired.put(owner, list);
                } catch (Exception e) {
                    // Keep the whole owner list rather than dropping valid-looking
                    // siblings when one item in that list is corrupt.
                    unreadableExpiredOwners.add(ownerKey);
                    plugin.getLogger().warning("Auction: preserving unreadable expired entries for '"
                            + ownerKey + "': " + e);
                }
            }
        }
    }

    private void save() {
        // Remove only entries which were loaded (and may now have changed or been
        // deleted). Unreadable raw entries stay in place for manual recovery.
        removeReplacedEntries(storage.yaml(), "items", unreadableListings);
        listings.forEach((id, listing) -> {
            String path = "items." + id;
            storage.yaml().set(path + ".type", listing.type.name());
            storage.yaml().set(path + ".seller", listing.seller.toString());
            storage.yaml().set(path + ".seller-name", listing.sellerName);
            storage.yaml().set(path + ".item", Base64.getEncoder().encodeToString(listing.item.serializeAsBytes()));
            storage.yaml().set(path + ".price", listing.price);
            storage.yaml().set(path + ".highest-bidder", listing.highestBidder == null ? null : listing.highestBidder.toString());
            storage.yaml().set(path + ".highest-bidder-name", listing.highestBidderName);
            storage.yaml().set(path + ".highest-bid", listing.highestBid);
            storage.yaml().set(path + ".listed", listing.listed);
            storage.yaml().set(path + ".expires", listing.expires);
            storage.yaml().set(path + ".claim-deadline", listing.claimDeadline);
        });
        removeReplacedEntries(storage.yaml(), "expired", unreadableExpiredOwners);
        expired.forEach((owner, list) -> {
            List<String> encoded = new ArrayList<>();
            for (Listing listing : list) {
                encoded.add(Base64.getEncoder().encodeToString(listing.item.serializeAsBytes()));
            }
            storage.yaml().set("expired." + owner, encoded);
        });
        storage.save();
    }

    /**
     * Removes entries which save() is about to rewrite, while retaining raw entries
     * which the loader could not understand. The keys are direct children of root.
     */
    static void removeReplacedEntries(org.bukkit.configuration.file.YamlConfiguration yaml,
                                      String root, Set<String> preservedKeys) {
        var section = yaml.getConfigurationSection(root);
        if (section == null) {
            return;
        }
        for (String key : new ArrayList<>(section.getKeys(false))) {
            if (!preservedKeys.contains(key)) {
                yaml.set(root + "." + key, null);
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /* help                                                               */
    /* ------------------------------------------------------------------ */

    /**
     * Parses the duration syntax used by the merged configuration. Unlike the
     * original plugin's Calendar-based helper, this returns a duration, not an
     * absolute timestamp. Malformed input and arithmetic overflow use the fallback
     * instead of throwing or producing a negative expiry.
     */
    static long duration(String raw, long fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        long total = 0;
        int end = 0;
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("(\\d+)\\s*([dhms])", java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(raw);
        while (matcher.find()) {
            // Do not silently ignore garbage between otherwise valid parts.
            if (!raw.substring(end, matcher.start()).isBlank()) {
                return fallback;
            }
            try {
                long value = Long.parseLong(matcher.group(1));
                long unit = switch (matcher.group(2).toLowerCase(Locale.ROOT)) {
                    case "d" -> 86_400_000L;
                    case "h" -> 3_600_000L;
                    case "m" -> 60_000L;
                    default -> 1000L;
                };
                total = Math.addExact(total, Math.multiplyExact(value, unit));
            } catch (ArithmeticException | NumberFormatException e) {
                return fallback;
            }
            end = matcher.end();
        }
        if (end == 0 || !raw.substring(end).isBlank() || total <= 0) {
            return fallback;
        }
        return total;
    }

    /** Adds a duration without wrapping a deadline into the past. */
    static long deadline(long now, long duration, long fallback) {
        try {
            return Math.addExact(now, duration);
        } catch (ArithmeticException overflow) {
            try {
                return Math.addExact(now, fallback);
            } catch (ArithmeticException fallbackOverflow) {
                return Long.MAX_VALUE;
            }
        }
    }

    /** A finite, non-negative stored amount; zero is allowed only for an absent bid. */
    static Double storedAmount(Object value, boolean allowZero) {
        if (!(value instanceof Number number)) {
            return null;
        }
        double amount = number.doubleValue();
        if (!Double.isFinite(amount) || amount < 0 || (!allowZero && amount == 0)) {
            return null;
        }
        return amount == 0 ? 0.0 : amount;
    }

    /** Reads an exact, non-negative epoch-millisecond value from YAML. */
    static Long storedTimestamp(Object value) {
        if (value instanceof Byte || value instanceof Short
                || value instanceof Integer || value instanceof Long) {
            long timestamp = ((Number) value).longValue();
            return timestamp >= 0 ? timestamp : null;
        }
        if (value instanceof Float || value instanceof Double) {
            double timestamp = ((Number) value).doubleValue();
            if (!Double.isFinite(timestamp) || timestamp < 0 || timestamp != Math.rint(timestamp)
                    || timestamp >= 0x1.0p63) {
                return null;
            }
            return (long) timestamp;
        }
        return null;
    }

    private Economy economy() {
        RegisteredServiceProvider<Economy> registration =
                plugin.getServer().getServicesManager().getRegistration(Economy.class);
        return registration == null ? null : registration.getProvider();
    }

    private List<Listing> activeOfType(Type type) {
        return listings.values().stream()
                .filter(listing -> listing.type == type)
                .sorted(Comparator.comparingLong(listing -> listing.listed))
                .toList();
    }

    /* ------------------------------------------------------------------ */
    /* listing / buying (CrazyManager)                                    */
    /* ------------------------------------------------------------------ */

    private void createListing(Player player, Type type, double price) {
        ItemStack item = player.getInventory().getItemInMainHand();
        if (item.getType() == Material.AIR) {
            player.sendMessage(msgComponent("no-item"));
            return;
        }
        if (cfgBool("settings.disallow-damaged-items", true) && item.getItemMeta() instanceof org.bukkit.inventory.meta.Damageable damageable
                && damageable.hasDamage()) {
            player.sendMessage(msgComponent("damaged-item"));
            return;
        }
        if (!Money.isUsable(price) || price >= Money.MAX_ROUNDABLE) {
            player.sendMessage(msgComponent("invalid-price"));
            return;
        }
        double min = cfgDouble(type == Type.SELL ? "settings.minimum-sell-price" : "settings.minimum-bid-price", 10);
        double max = cfgDouble(type == Type.SELL ? "settings.max-sell-price" : "settings.max-bid-price", 1_000_000);
        if (price < min) {
            player.sendMessage(msgComponent("price-too-low", "min", String.valueOf(min)));
            return;
        }
        if (price > max) {
            player.sendMessage(msgComponent("price-too-high", "max", String.valueOf(max)));
            return;
        }
        if (type == Type.SELL && !cfgBool("settings.feature-toggle.selling", true)) {
            player.sendMessage(msgComponent("selling-disabled"));
            return;
        }
        if (type == Type.BID && !cfgBool("settings.feature-toggle.bidding", true)) {
            player.sendMessage(msgComponent("bidding-disabled"));
            return;
        }
        Listing listing = new Listing();
        listing.id = UUID.randomUUID();
        listing.type = type;
        listing.seller = player.getUniqueId();
        listing.sellerName = player.getName();
        listing.item = item.clone();
        listing.price = price;
        listing.listed = System.currentTimeMillis();
        long fallbackDuration = type == Type.SELL ? 172_800_000L : 150_000L;
        long duration = duration(cfgString(type == Type.SELL ? "settings.sell-time" : "settings.bid-time",
                type == Type.SELL ? "2d" : "2m30s"), fallbackDuration);
        listing.expires = deadline(listing.listed, duration, fallbackDuration);
        player.getInventory().setItemInMainHand(null);
        listings.put(listing.id, listing);
        save();
        player.sendMessage(msgComponent(type == Type.SELL ? "listed-sell" : "listed-bid",
                "item", itemName(listing.item), "price", String.valueOf(price), "time", formatDuration(duration)));
        if (cfgBool("settings.broadcast-listing", true)) {
            for (Player online : plugin.getServer().getOnlinePlayers()) {
                if (!online.getUniqueId().equals(player.getUniqueId())) {
                    online.sendMessage(msgComponent("broadcast-listing",
                            "player", player.getName(), "item", itemName(listing.item), "price", String.valueOf(price)));
                }
            }
        }
    }

    private void buy(Player buyer, Listing listing) {
        if (listing == null) {
            buyer.sendMessage(msgComponent("listing-gone"));
            return;
        }
        if (listing.seller.equals(buyer.getUniqueId())) {
            buyer.sendMessage(msgComponent("own-listing"));
            return;
        }
        if (listing.type != Type.SELL) {
            bid(buyer, listing, listing.highestBid > 0
                    ? listing.highestBid + cfgDouble("settings.bid-increment", 1)
                    : listing.price);
            return;
        }
        if (!Money.isUsable(listing.price) || listing.price >= Money.MAX_ROUNDABLE) {
            buyer.sendMessage(msgComponent("invalid-price"));
            return;
        }
        Economy economy = economy();
        if (economy == null) {
            buyer.sendMessage(msgComponent("no-economy"));
            return;
        }
        if (!economy.has(buyer, listing.price)) {
            buyer.sendMessage(msgComponent("not-enough-money", "price", String.valueOf(listing.price)));
            return;
        }
        if (!Money.take(economy, buyer, listing.price)) {
            buyer.sendMessage(msgComponent("not-enough-money", "price", String.valueOf(listing.price)));
            return;
        }
        economy.depositPlayer(plugin.getServer().getOfflinePlayer(listing.seller), listing.price);
        listings.remove(listing.id);
        save();
        giveItem(buyer, listing.item);
        buyer.sendMessage(msgComponent("bought-item",
                "item", itemName(listing.item), "price", String.valueOf(listing.price)));
        Player sellerOnline = plugin.getServer().getPlayer(listing.seller);
        if (sellerOnline != null) {
            sellerOnline.sendMessage(msgComponent("item-sold",
                    "item", itemName(listing.item), "price", String.valueOf(listing.price), "buyer", buyer.getName()));
        }
        playSound(buyer, cfgString("settings.sounds.sold-item-sound", "UI_BUTTON_CLICK"));
    }

    private void bid(Player bidder, Listing listing, double amount) {
        if (listing == null || listing.type != Type.BID) {
            bidder.sendMessage(msgComponent("listing-gone"));
            return;
        }
        if (listing.seller.equals(bidder.getUniqueId())) {
            bidder.sendMessage(msgComponent("own-listing"));
            return;
        }
        if (!Money.isUsable(amount) || amount >= Money.MAX_ROUNDABLE
                || !Double.isFinite(listing.highestBid) || listing.highestBid < 0
                || amount <= listing.highestBid) {
            // In particular, never refund the previous bidder after accepting a
            // NaN, negative, or non-increasing amount.
            bidder.sendMessage(msgComponent("invalid-price"));
            return;
        }
        Economy economy = economy();
        if (economy == null) {
            bidder.sendMessage(msgComponent("no-economy"));
            return;
        }
        if (!economy.has(bidder, amount)) {
            bidder.sendMessage(msgComponent("not-enough-money", "price", String.valueOf(amount)));
            return;
        }
        if (!Money.take(economy, bidder, amount)) {
            bidder.sendMessage(msgComponent("not-enough-money", "price", String.valueOf(amount)));
            return;
        }
        if (listing.highestBidder != null) {
            economy.depositPlayer(plugin.getServer().getOfflinePlayer(listing.highestBidder), listing.highestBid);
            Player previous = plugin.getServer().getPlayer(listing.highestBidder);
            if (previous != null) {
                previous.sendMessage(msgComponent("outbid",
                        "item", itemName(listing.item), "price", String.valueOf(amount)));
            }
        }
        listing.highestBid = amount;
        listing.highestBidder = bidder.getUniqueId();
        listing.highestBidderName = bidder.getName();
        save();
        bidder.sendMessage(msgComponent("bid-placed",
                "item", itemName(listing.item), "price", String.valueOf(amount)));
        playSound(bidder, cfgString("settings.sounds.bid-sound", "ENTITY_EXPERIENCE_ORB_PICKUP"));
    }

    private void expireListings() {
        long now = System.currentTimeMillis();
        boolean changed = false;
        for (Listing listing : new ArrayList<>(listings.values())) {
            if (listing.expires > now) {
                continue;
            }
            changed = true;
            listings.remove(listing.id);
            if (listing.type == Type.BID && listing.highestBidder != null) {
                // winner claims the item, the seller gets the money (already held)
                Economy economy = economy();
                if (economy != null) {
                    economy.depositPlayer(plugin.getServer().getOfflinePlayer(listing.seller), listing.highestBid);
                }
                listing.claimDeadline = deadline(now,
                        duration(cfgString("settings.bid-winner-time", "20d"), 1_728_000_000L), 1_728_000_000L);
                expired.computeIfAbsent(listing.highestBidder, k -> new ArrayList<>()).add(listing);
                Player winner = plugin.getServer().getPlayer(listing.highestBidder);
                if (winner != null) {
                    winner.sendMessage(msgComponent("bid-won",
                            "item", itemName(listing.item), "price", String.valueOf(listing.highestBid)));
                }
                Player seller = plugin.getServer().getPlayer(listing.seller);
                if (seller != null) {
                    seller.sendMessage(msgComponent("bid-sold",
                            "item", itemName(listing.item), "price", String.valueOf(listing.highestBid)));
                }
            } else {
                expired.computeIfAbsent(listing.seller, k -> new ArrayList<>()).add(listing);
                Player seller = plugin.getServer().getPlayer(listing.seller);
                if (seller != null) {
                    seller.sendMessage(msgComponent("listing-expired",
                            "item", itemName(listing.item), "price", String.valueOf(listing.price)));
                }
            }
        }
        if (changed) {
            save();
        }
    }

    private void giveItem(Player player, ItemStack item) {
        Items.giveOrDrop(player, item.clone());
    }

    private void playSound(Player player, String raw) {
        try {
            player.playSound(player.getLocation(), org.bukkit.Sound.valueOf(raw.toUpperCase(Locale.ROOT)), 1f, 1f);
        } catch (IllegalArgumentException ignored) {
            // unknown sound
        }
    }

    private String itemName(ItemStack item) {
        if (item == null) {
            return "?";
        }
        if (item.getItemMeta() != null && item.getItemMeta().hasDisplayName()) {
            return Text.plain(item.getItemMeta().displayName());
        }
        return item.getType().name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    private String formatDuration(long millis) {
        long seconds = millis / 1000L;
        long days = seconds / 86400;
        long hours = (seconds % 86400) / 3600;
        long minutes = (seconds % 3600) / 60;
        long secs = seconds % 60;
        StringBuilder out = new StringBuilder();
        if (days > 0) {
            out.append(days).append("d ");
        }
        if (hours > 0) {
            out.append(hours).append("h ");
        }
        if (minutes > 0) {
            out.append(minutes).append("m ");
        }
        if (secs > 0 || out.isEmpty()) {
            out.append(secs).append("s");
        }
        return out.toString().trim();
    }

    /* ------------------------------------------------------------------ */
    /* GUI                                                                */
    /* ------------------------------------------------------------------ */

    private void openBrowse(Player player, Type type, int page) {
        List<Listing> list = activeOfType(type);
        int perPage = 45;
        int pages = Math.max(1, (list.size() + perPage - 1) / perPage);
        int current = Math.max(0, Math.min(page, pages - 1));
        String title = cfgString("settings.gui-name", "&4Auction House&8")
                + " - " + (type == Type.SELL ? "Sell" : "Bid") + " " + (current + 1) + "/" + pages;
        Inventory inventory = Bukkit.createInventory(null, 54, Text.parse(title));
        ownView(plainTitleOf(title));
        List<UUID> ids = new ArrayList<>();
        int index = 0;
        for (int i = current * perPage; i < Math.min(list.size(), (current + 1) * perPage); i++) {
            Listing listing = list.get(i);
            ItemStack display = listing.item.clone();
            if (display.getItemMeta() != null) {
                ItemMeta meta = display.getItemMeta();
                List<net.kyori.adventure.text.Component> lore = new ArrayList<>();
                List<String> template = cfgStringList(type == Type.SELL
                        ? "settings.gui-settings.selling-item-lore"
                        : "settings.gui-settings.bidding-item-lore");
                if (template.isEmpty()) {
                    template = List.of("&7-------------------------",
                            type == Type.SELL ? "&aClick here to purchase." : "&aClick here to bid.",
                            "", "&9Price: &e$%price%", "&9Seller: &e%seller%",
                            "&9Time Left: &e%time%", "&7-------------------------");
                }
                for (String line : template) {
                    lore.add(Text.parse(line
                            .replace("%price%", String.valueOf(listing.highestBid > 0 ? listing.highestBid : listing.price))
                            .replace("%seller%", listing.sellerName)
                            .replace("%time%", formatDuration(Math.max(0, listing.expires - System.currentTimeMillis())))));
                }
                meta.lore(lore);
                display.setItemMeta(meta);
            }
            inventory.setItem(index++, display);
            ids.add(listing.id);
        }
        // navigation
        if (current > 0) {
            inventory.setItem(45, button(Material.ARROW, "<gold>Previous page"));
        }
        if (current + 1 < pages) {
            inventory.setItem(53, button(Material.ARROW, "<gold>Next page"));
        }
        inventory.setItem(49, button(Material.CHEST, "<gold>" + (type == Type.SELL ? "Sell listings" : "Bid listings")));
        openMenus.put(player.getUniqueId(), ids);
        openModes.put(player.getUniqueId(), "browse-" + type.name() + "-" + current);
        player.openInventory(inventory);
    }

    /**
     * Reads the page from the private browse mode, not from a player-visible title.
     * The mode is generated by {@link #openBrowse(Player, Type, int)}; the fallback
     * still protects the click handler if a stale session ever contains bad data.
     */
    static Integer parseBrowsePage(String mode) {
        if (mode == null) {
            return null;
        }
        int separator = mode.lastIndexOf('-');
        if (separator < 0) {
            return null;
        }
        String prefix = mode.substring(0, separator);
        if (!prefix.equals("browse-SELL") && !prefix.equals("browse-BID")) {
            return null;
        }
        String rawPage = mode.substring(separator + 1);
        if (rawPage.isEmpty() || !rawPage.chars().allMatch(c -> c >= '0' && c <= '9')) {
            return null;
        }
        try {
            return Integer.valueOf(rawPage);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private ItemStack button(Material material, String name) {
        ItemStack item = new ItemStack(material);
        if (item.getItemMeta() != null) {
            ItemMeta meta = item.getItemMeta();
            meta.displayName(Text.parse(name));
            item.setItemMeta(meta);
        }
        return item;
    }

    private void openOwnListings(Player player) {
        List<Listing> own = listings.values().stream()
                .filter(listing -> listing.seller.equals(player.getUniqueId()))
                .sorted(Comparator.comparingLong(listing -> listing.listed))
                .toList();
        Inventory inventory = Bukkit.createInventory(null, 54,
                Text.parse(cfgString("settings.players-current-items", "&8Your Current Listings")));
        ownView(plainTitleOf(cfgString("settings.players-current-items", "&8Your Current Listings")));
        List<UUID> ids = new ArrayList<>();
        int index = 0;
        for (Listing listing : own) {
            if (index >= 45) {
                break;
            }
            ItemStack display = listing.item.clone();
            if (display.getItemMeta() != null) {
                ItemMeta meta = display.getItemMeta();
                List<String> template = cfgStringList("settings.gui-settings.current-lore");
                if (template.isEmpty()) {
                    template = List.of("&7-------------------------", "&aClick here to cancel.",
                            "", "&9Price: &e$%price%", "&7-------------------------");
                }
                List<net.kyori.adventure.text.Component> lore = new ArrayList<>();
                for (String line : template) {
                    lore.add(Text.parse(line
                            .replace("%price%", String.valueOf(listing.highestBid > 0 ? listing.highestBid : listing.price))
                            .replace("%time%", formatDuration(Math.max(0, listing.expires - System.currentTimeMillis())))));
                }
                meta.lore(lore);
                display.setItemMeta(meta);
            }
            inventory.setItem(index++, display);
            ids.add(listing.id);
        }
        openMenus.put(player.getUniqueId(), ids);
        openModes.put(player.getUniqueId(), "own");
        player.openInventory(inventory);
    }

    private void openExpired(Player player) {
        List<Listing> own = expired.getOrDefault(player.getUniqueId(), List.of());
        Inventory inventory = Bukkit.createInventory(null, 54,
                Text.parse(cfgString("settings.cancelled-expired-items", "&8Canceled/Expired Listings")));
        ownView(plainTitleOf(cfgString("settings.cancelled-expired-items", "&8Canceled/Expired Listings")));
        List<UUID> ids = new ArrayList<>();
        int index = 0;
        for (Listing listing : own) {
            if (index >= 54) {
                break;
            }
            inventory.setItem(index++, listing.item.clone());
            ids.add(listing.id);
        }
        openMenus.put(player.getUniqueId(), ids);
        openModes.put(player.getUniqueId(), "expired");
        player.openInventory(inventory);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        String mode = openModes.get(player.getUniqueId());
        if (mode == null) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() == null || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        List<UUID> ids = openMenus.getOrDefault(player.getUniqueId(), List.of());
        int slot = event.getSlot();
        if (mode.startsWith("browse-")) {
            Type type = mode.contains("BID") ? Type.BID : Type.SELL;
            if (slot == 45 || slot == 53) {
                Integer page = parseBrowsePage(mode);
                if (page == null) {
                    // Do not let a corrupt private session break every subsequent
                    // click in this inventory. The mode is never user-editable.
                    openModes.remove(player.getUniqueId());
                    openMenus.remove(player.getUniqueId());
                    player.closeInventory();
                    return;
                }
                openBrowse(player, type, slot == 45 ? page - 1 : page + 1);
                return;
            }
            if (slot < ids.size()) {
                Listing listing = listings.get(ids.get(slot));
                if (listing == null) {
                    player.sendMessage(msgComponent("listing-gone"));
                    player.closeInventory();
                    return;
                }
                if (listing.type == Type.SELL) {
                    buy(player, listing);
                } else {
                    double next = listing.highestBid > 0
                            ? listing.highestBid + cfgDouble("settings.bid-increment", 1)
                            : listing.price;
                    bid(player, listing, next);
                }
                player.closeInventory();
            }
            return;
        }
        if (mode.equals("own")) {
            if (slot < ids.size()) {
                Listing listing = listings.remove(ids.get(slot));
                if (listing != null) {
                    List<Listing> ownExpired = expired.computeIfAbsent(player.getUniqueId(), k -> new ArrayList<>());
                    ownExpired.add(listing);
                    if (listing.type == Type.BID && listing.highestBidder != null) {
                        Economy economy = economy();
                        if (economy != null) {
                            economy.depositPlayer(plugin.getServer().getOfflinePlayer(listing.highestBidder), listing.highestBid);
                        }
                    }
                    save();
                    player.sendMessage(msgComponent("listing-cancelled", "item", itemName(listing.item)));
                    player.closeInventory();
                }
            }
            return;
        }
        if (mode.equals("expired")) {
            List<Listing> ownExpired = expired.get(player.getUniqueId());
            if (ownExpired == null) {
                return;
            }
            if (slot < ownExpired.size()) {
                Listing listing = ownExpired.remove(slot);
                giveItem(player, listing.item);
                if (ownExpired.isEmpty()) {
                    expired.remove(player.getUniqueId());
                }
                save();
                player.sendMessage(msgComponent("collected", "item", itemName(listing.item)));
                player.closeInventory();
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /* command (AuctionCommand)                                            */
    /* ------------------------------------------------------------------ */

    private final class AuctionCommand implements org.bukkit.command.CommandExecutor, org.bukkit.command.TabCompleter {
        @Override
        public boolean onCommand(@NotNull org.bukkit.command.CommandSender sender,
                                 @NotNull org.bukkit.command.Command command,
                                 @NotNull String label, String @NotNull [] args) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(plugin.getLang().component("players-only"));
                return true;
            }
            if (args.length == 0) {
                openBrowse(player, Type.SELL, 0);
                return true;
            }
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "sell", "bid" -> {
                    Type type = args[0].equalsIgnoreCase("sell") ? Type.SELL : Type.BID;
                    if (args.length < 2) {
                        player.sendMessage(msgComponent("usage"));
                        return true;
                    }
                    Double price = Money.parse(args[1]);
                    if (price == null) {
                        player.sendMessage(msgComponent("invalid-price"));
                        return true;
                    }
                    createListing(player, type, price);
                }
                case "view", "browse" -> openBrowse(player, args.length > 1 && args[1].equalsIgnoreCase("bid")
                        ? Type.BID : Type.SELL, 0);
                case "listed" -> openOwnListings(player);
                case "expired", "collect" -> openExpired(player);
                case "help" -> {
                    player.sendMessage(msgComponent("help-header"));
                    for (String line : cfgStringList("messages.help")) {
                        player.sendMessage(Text.parse(line));
                    }
                }
                case "reload" -> {
                    if (!player.hasPermission("samplese.auction.admin")) {
                        player.sendMessage(plugin.getLang().component("no-permission"));
                        return true;
                    }
                    reloadConfig();
                    player.sendMessage(msgComponent("reloaded"));
                }
                case "force_end_all" -> {
                    if (!player.hasPermission("samplese.auction.admin")) {
                        player.sendMessage(plugin.getLang().component("no-permission"));
                        return true;
                    }
                    int count = 0;
                    for (Listing listing : new ArrayList<>(listings.values())) {
                        listings.remove(listing.id);
                        expired.computeIfAbsent(listing.seller, k -> new ArrayList<>()).add(listing);
                        count++;
                    }
                    save();
                    player.sendMessage(msgComponent("force-ended", "count", String.valueOf(count)));
                }
                default -> player.sendMessage(msgComponent("usage"));
            }
            return true;
        }

        @Override
        public List<String> onTabComplete(@NotNull org.bukkit.command.CommandSender sender,
                                          @NotNull org.bukkit.command.Command command,
                                          @NotNull String alias, String @NotNull [] args) {
            if (args.length == 1) {
                return List.of("sell", "bid", "view", "listed", "expired", "help", "reload", "force_end_all")
                        .stream().filter(option -> option.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
            }
            if (args.length == 2 && (args[0].equalsIgnoreCase("sell") || args[0].equalsIgnoreCase("bid"))) {
                return List.of("10", "100", "1000", "10000");
            }
            if (args.length == 2 && args[0].equalsIgnoreCase("view")) {
                return List.of("sell", "bid");
            }
            return List.of();
        }
    }

    /**
     * A drag never fires InventoryClickEvent, so cancelling clicks alone does not
     * protect a menu: dragging an item into the top inventory would move it. Every
     * GUI that cancels clicks needs this too.
     */
    @EventHandler
    public void onDrag(org.bukkit.event.inventory.InventoryDragEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!openModes.containsKey(player.getUniqueId())) {
            return;
        }
        // Only a drag that reaches the menu matters; dragging inside the player's
        // own inventory must stay untouched.
        int topSize = event.getView().getTopInventory().getSize();
        for (int raw : event.getInventorySlots()) {
            if (raw < topSize) {
                event.setCancelled(true);
                return;
            }
        }
    }
}
