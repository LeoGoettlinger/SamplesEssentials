package su.samplecraft.essentials.util;

import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.OfflinePlayer;

/**
 * Money helpers.
 *
 * <p>Every Vault call returns an {@link EconomyResponse}. Ignoring it is the classic
 * way to hand out goods for money that never left the buyer's account: another
 * purchase can drain the balance between {@code has()} and {@code withdrawPlayer()},
 * and a failed economy backend reports the failure only in that response.</p>
 */
public final class Money {

    private Money() {
    }

    /**
     * Withdraws the amount and reports whether it really happened.
     *
     * @return true when the money was taken; false when the caller must abort
     */
    public static boolean take(Economy economy, OfflinePlayer player, double amount) {
        if (economy == null) {
            return false;
        }
        if (amount <= 0) {
            return true;
        }
        if (!economy.has(player, amount)) {
            return false;
        }
        EconomyResponse response = economy.withdrawPlayer(player, amount);
        return response != null && response.transactionSuccess();
    }

    /** Pays the amount if the economy accepted it; returns whether it did. */
    public static boolean give(Economy economy, OfflinePlayer player, double amount) {
        if (economy == null) {
            return false;
        }
        if (amount <= 0) {
            return true;
        }
        EconomyResponse response = economy.depositPlayer(player, amount);
        return response != null && response.transactionSuccess();
    }
}
