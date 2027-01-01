package su.samplecraft.essentials.util;

import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.Map;

/**
 * Inventory hand-off helpers.
 *
 * <p>{@link org.bukkit.inventory.PlayerInventory#addItem} silently swallows
 * whatever does not fit when its return value is ignored. Every place that pays
 * a player an item (kit, wand, auction win, grave) has to handle that, otherwise
 * the item is gone for good - and for a one-off kit the player has already been
 * marked as claimed.
 */
public final class Items {

    private Items() {
    }

    /**
     * Adds the stacks and drops whatever does not fit at the player's feet.
     * Never loses an item; returns the number of stacks that had to be dropped.
     */
    public static int giveOrDrop(Player player, ItemStack... stacks) {
        return handoff(player, true, stacks);
    }

    /**
     * Adds the stacks and drops leftovers with {@code World.dropItem} at the
     * player's exact location.
     *
     * <p>This preserves the AxTrade/AxAFKZone hand-off behaviour. Use
     * {@link #giveOrDrop(Player, ItemStack...)} when a natural, scattered drop is
     * wanted instead.
     */
    public static int giveOrDropAt(Player player, ItemStack... stacks) {
        return handoff(player, false, stacks);
    }

    private static int handoff(Player player, boolean naturally, ItemStack... stacks) {
        Map<Integer, ItemStack> leftover = player.getInventory().addItem(stacks);
        int dropped = 0;
        for (ItemStack rest : leftover.values()) {
            if (naturally) {
                player.getWorld().dropItemNaturally(player.getLocation(), rest);
            } else {
                player.getWorld().dropItem(player.getLocation(), rest);
            }
            dropped++;
        }
        return dropped;
    }

    /**
     * Adds one stack, dropping it at the player's feet when the inventory is full.
     * Returns true when nothing had to be dropped.
     */
    public static boolean give(Player player, ItemStack stack) {
        return giveOrDrop(player, stack) == 0;
    }

    /** Convenience overload for a batch of stacks. */
    public static void giveOrDropAll(Player player, List<ItemStack> stacks) {
        if (stacks == null || stacks.isEmpty()) {
            return;
        }
        giveOrDrop(player, stacks.toArray(new ItemStack[0]));
    }
}
