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
        // Anything at or above this cannot be rounded without the intermediate value
        // overflowing a long, and round() would then return a different sum than the
        // player typed. Refusing it here keeps the rest of the code simple.
        if (value >= MAX_ROUNDABLE) {
            return null;
        }
        return value;
    }

    /**
     * Largest amount {@link #round(double)} can handle.
     *
     * <p>{@code Math.round} saturates at {@link Long#MAX_VALUE}, so {@code value * 100}
     * must stay below it. One hundredth of that, with room to spare.
     */
    public static final double MAX_ROUNDABLE = Long.MAX_VALUE / 100.0;

    /**
     * Whether a value can be used as an amount at all.
     *
     * <p>{@code NaN} answers {@code false} to every comparison, so a guard written as
     * {@code value <= 0} lets it through - and once a NaN reaches a stored balance or an
     * experience total it stays there: the value it was added to never compares true
     * again. The infinities behave the same way in the other direction.
     *
     * <p>Modules that parse their own arguments use this instead of repeating the check,
     * so there is one answer to "is this a usable number".
     */
    public static boolean isUsable(double value) {
        return Double.isFinite(value) && value > 0;
    }

    /** Rounds a parsed amount to two decimals, the precision every economy uses. */
    public static double round(double value) {
        if (!Double.isFinite(value)) {
            // Math.round(Infinity) has no long value to land on and throws. Callers
            // only reach this with a value parse() approved, but a rounding helper that
            // throws on one of its own doubles is a trap.
            return value;
        }
        // Scaling first would overflow the long for large amounts and clamp the result
        // to a different number. Past the limit the value already has no fractional
        // part left at two decimals, so it is returned as it is.
        if (Math.abs(value) >= MAX_ROUNDABLE) {
            return value;
        }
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
        if (!Double.isFinite(amount)) {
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
        if (!Double.isFinite(amount)) {
            return false;
        }
        if (amount <= 0) {
            return true;
        }
        EconomyResponse response = economy.depositPlayer(player, amount);
        return response != null && response.transactionSuccess();
    }
}
