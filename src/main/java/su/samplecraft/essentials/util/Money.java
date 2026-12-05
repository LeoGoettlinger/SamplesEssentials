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
     * Parses a user-typed amount, rejecting anything that is not a finite positive number.
     *
     * <p>{@link Double#parseDouble} happily accepts {@code NaN} and {@code Infinity}.
     * Both slip through ordinary range checks - {@code NaN < min} and {@code NaN > max}
     * are both false - and then poison every balance they touch. This is the single
     * place that decides what a legal amount looks like.</p>
     *
     * @return the amount, or {@code null} when the input is not a usable amount
     */
    public static Double parse(String raw) {
        if (raw == null) {
            return null;
        }
        double value;
        try {
            value = Double.parseDouble(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
        if (Double.isNaN(value) || Double.isInfinite(value) || value <= 0) {
            return null;
        }
        return value;
    }

    /** Rounds a parsed amount to two decimals, the precision every economy uses. */
    public static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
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
