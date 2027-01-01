package su.samplecraft.essentials.util;

import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers {@link Money}, the single gate every user-typed amount passes through.
 *
 * <p>The failure modes here are not cosmetic. An amount that slips through as
 * {@code NaN} or {@code Infinity} stops obeying every later comparison, and a
 * rounded amount that is silently clamped moves a different sum than the player
 * agreed to. The tests pin both down, and pin down that a refused transaction is
 * reported as a refusal instead of counted as a payment.
 */
class MoneyTest {

    /* ------------------------------------------------------------------ */
    /* a hand-written economy, no server needed                            */
    /* ------------------------------------------------------------------ */

    /**
     * Minimal stand-in for Vault. Only the methods {@link Money} calls are
     * implemented; everything else throws, so an accidental dependency on a
     * different overload shows up as a failing test rather than passing silently.
     */
    private static final class FakeEconomy implements Economy {

        private final boolean hasEnough;
        private final boolean transactionSucceeds;
        private final boolean nullResponse;

        private boolean withdrawCalled;
        private boolean depositCalled;
        private double lastWithdraw;
        private double lastDeposit;

        FakeEconomy(boolean hasEnough, boolean transactionSucceeds) {
            this(hasEnough, transactionSucceeds, false);
        }

        FakeEconomy(boolean hasEnough, boolean transactionSucceeds, boolean nullResponse) {
            this.hasEnough = hasEnough;
            this.transactionSucceeds = transactionSucceeds;
            this.nullResponse = nullResponse;
        }

        @Override
        public boolean has(OfflinePlayer player, double amount) {
            return hasEnough;
        }

        @Override
        public EconomyResponse withdrawPlayer(OfflinePlayer player, double amount) {
            withdrawCalled = true;
            lastWithdraw = amount;
            if (nullResponse) {
                return null;
            }
            return new EconomyResponse(amount, 0,
                    transactionSucceeds ? EconomyResponse.ResponseType.SUCCESS
                            : EconomyResponse.ResponseType.FAILURE,
                    transactionSucceeds ? null : "declined");
        }

        @Override
        public EconomyResponse depositPlayer(OfflinePlayer player, double amount) {
            depositCalled = true;
            lastDeposit = amount;
            if (nullResponse) {
                return null;
            }
            return new EconomyResponse(amount, 0,
                    transactionSucceeds ? EconomyResponse.ResponseType.SUCCESS
                            : EconomyResponse.ResponseType.FAILURE,
                    transactionSucceeds ? null : "declined");
        }

        /* everything below is deliberately unused by Money */
        @Override public boolean isEnabled() { throw new UnsupportedOperationException(); }
        @Override public String getName() { throw new UnsupportedOperationException(); }
        @Override public boolean hasBankSupport() { throw new UnsupportedOperationException(); }
        @Override public int fractionalDigits() { throw new UnsupportedOperationException(); }
        @Override public String format(double amount) { throw new UnsupportedOperationException(); }
        @Override public String currencyNamePlural() { throw new UnsupportedOperationException(); }
        @Override public String currencyNameSingular() { throw new UnsupportedOperationException(); }
        @Override public boolean hasAccount(String playerName) { throw new UnsupportedOperationException(); }
        @Override public boolean hasAccount(OfflinePlayer player) { throw new UnsupportedOperationException(); }
        @Override public double getBalance(String playerName) { throw new UnsupportedOperationException(); }
        @Override public double getBalance(OfflinePlayer player) { throw new UnsupportedOperationException(); }
        @Override public double getBalance(String playerName, String world) { throw new UnsupportedOperationException(); }
        @Override public double getBalance(OfflinePlayer player, String world) { throw new UnsupportedOperationException(); }
        @Override public boolean has(String playerName, double amount) { throw new UnsupportedOperationException(); }
        @Override public boolean has(String playerName, String worldName, double amount) { throw new UnsupportedOperationException(); }
        @Override public boolean has(OfflinePlayer player, String worldName, double amount) { throw new UnsupportedOperationException(); }
        @Override public EconomyResponse withdrawPlayer(String playerName, double amount) { throw new UnsupportedOperationException(); }
        @Override public EconomyResponse withdrawPlayer(String playerName, String worldName, double amount) { throw new UnsupportedOperationException(); }
        @Override public EconomyResponse withdrawPlayer(OfflinePlayer player, String worldName, double amount) { throw new UnsupportedOperationException(); }
        @Override public EconomyResponse depositPlayer(String playerName, double amount) { throw new UnsupportedOperationException(); }
        @Override public EconomyResponse depositPlayer(String playerName, String worldName, double amount) { throw new UnsupportedOperationException(); }
        @Override public EconomyResponse depositPlayer(OfflinePlayer player, String worldName, double amount) { throw new UnsupportedOperationException(); }
        @Override public boolean createPlayerAccount(String playerName) { throw new UnsupportedOperationException(); }
        @Override public boolean createPlayerAccount(OfflinePlayer player) { throw new UnsupportedOperationException(); }
        @Override public boolean createPlayerAccount(String playerName, String worldName) { throw new UnsupportedOperationException(); }
        @Override public boolean createPlayerAccount(OfflinePlayer player, String worldName) { throw new UnsupportedOperationException(); }
        @Override public List<String> getBanks() { throw new UnsupportedOperationException(); }
    }

    /** Vault only uses the player for the account lookup, which the fake ignores. */
    private static final OfflinePlayer PLAYER = null;

    /* ------------------------------------------------------------------ */
    /* parse                                                               */
    /* ------------------------------------------------------------------ */

    @Nested
    @DisplayName("parse")
    class Parsing {

        @ParameterizedTest(name = "[{index}] \"{0}\"")
        @ValueSource(strings = {"1", "1.5", "0.01", "1000000", ".5"})
        @DisplayName("accepts an ordinary positive amount")
        void acceptsPositive(String raw) {
            Double parsed = Money.parse(raw);
            assertNotNull(parsed, "should have parsed: " + raw);
            assertTrue(parsed > 0, "should be positive: " + parsed);
        }

        @Test
        @DisplayName("rounds nothing away while parsing")
        void keepsPrecision() {
            assertEquals(1.5, Money.parse("1.5"), 1e-9);
            assertEquals(0.01, Money.parse("0.01"), 1e-9);
        }

        @Test
        @DisplayName("trims surrounding whitespace")
        void trims() {
            assertEquals(2.0, Money.parse("  2  "), 1e-9);
        }

        @ParameterizedTest(name = "[{index}] \"{0}\"")
        @ValueSource(strings = {"NaN", "Infinity", "-Infinity", "0", "-5", "-0.01", "abc", "", "  ", "1,5", "1e400"})
        @DisplayName("rejects anything that is not a finite positive number")
        void rejectsGarbage(String raw) {
            assertNull(Money.parse(raw), "should have been rejected: " + raw);
        }

        @Test
        @DisplayName("rejects null")
        void rejectsNull() {
            assertNull(Money.parse(null));
        }

        @Test
        @DisplayName("rejects an amount too large to round without clamping")
        void rejectsAmountBeyondRounding() {
            // round() multiplies by 100 and Math.round saturates at Long.MAX_VALUE,
            // so 1e17 would silently become 9.22e16 - a different sum. It has to be
            // refused at the gate instead.
            assertNull(Money.parse("1e17"), "1e17 cannot survive round(), so it must not parse");
            assertNull(Money.parse("1e308"), "1e308 cannot survive round(), so it must not parse");
        }

        @Test
        @DisplayName("still accepts the largest amount that rounds exactly")
        void acceptsLargestSafeAmount() {
            Double parsed = Money.parse("90000000000000");  // 9e13, safely below the clamp
            assertNotNull(parsed);
            assertEquals(90000000000000.0, parsed, 1.0);
            assertEquals(parsed, Money.round(parsed), 1e-6);
        }
    }

    /* ------------------------------------------------------------------ */
    /* round                                                               */
    /* ------------------------------------------------------------------ */

    @Nested
    @DisplayName("round")
    class Rounding {

        @Test
        @DisplayName("rounds to two decimals")
        void roundsToTwoDecimals() {
            assertEquals(2.68, Money.round(2.675), 1e-9);
            assertEquals(0.3, Money.round(0.1 + 0.2), 1e-9);
        }

        @Test
        @DisplayName("follows binary representation at an exact half")
        void halfCentFollowsBinary() {
            // 1.005 is stored just below the half, so 1.005 * 100 is 100.4999... and the
            // result is 1.0. Pinned as behaviour, not as a wish: a money helper that
            // pretends to round decimal halves exactly would need BigDecimal throughout.
            assertEquals(1.0, Money.round(1.005), 1e-9);
            // 2.675 happens to land above the half, so it rounds up.
            assertEquals(2.68, Money.round(2.675), 1e-9);
        }

        @Test
        @DisplayName("leaves an exact amount unchanged")
        void exactAmountUnchanged() {
            assertEquals(5.0, Money.round(5.0), 1e-9);
            assertEquals(5.55, Money.round(5.55), 1e-9);
        }

        @Test
        @DisplayName("does not clamp a large amount to a different number")
        void doesNotClamp() {
            // The old implementation returned 9.22e16 here instead of the input.
            double large = 1e17;
            assertEquals(large, Money.round(large), 1.0);
        }

        @Test
        @DisplayName("does not throw on an infinite amount")
        void infiniteDoesNotThrow() {
            // Math.round(Infinity) is not representable as a long and used to throw.
            double rounded = Money.round(Double.POSITIVE_INFINITY);
            assertTrue(Double.isInfinite(rounded), "an infinite input must not become finite");
        }
    }

    /* ------------------------------------------------------------------ */
    /* isUsable                                                            */
    /* ------------------------------------------------------------------ */

    @Nested
    @DisplayName("isUsable")
    class Usable {

        @Test
        @DisplayName("rejects NaN, which slips past a plain comparison")
        void rejectsNaN() {
            // The reason this helper exists: every comparison against NaN is false, so
            // "if (value <= 0) return;" does not catch it and it lands in a stored total.
            assertFalse(Double.NaN <= 0, "precondition: NaN is not <= 0");
            assertFalse(Money.isUsable(Double.NaN));
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(doubles = {Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
        @DisplayName("rejects the infinities")
        void rejectsInfinities(double value) {
            assertFalse(Money.isUsable(value));
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(doubles = {0, -1, -0.01})
        @DisplayName("rejects zero and negatives")
        void rejectsNonPositive(double value) {
            assertFalse(Money.isUsable(value));
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(doubles = {0.01, 1, 1000000})
        @DisplayName("accepts a positive finite amount")
        void acceptsPositive(double value) {
            assertTrue(Money.isUsable(value));
        }
    }

    /* ------------------------------------------------------------------ */
    /* take                                                                */
    /* ------------------------------------------------------------------ */

    @Nested
    @DisplayName("take")
    class Take {

        @Test
        @DisplayName("reports success only when the backend confirmed it")
        void successOnlyWhenConfirmed() {
            FakeEconomy economy = new FakeEconomy(true, true);
            assertTrue(Money.take(economy, PLAYER, 10));
            assertTrue(economy.withdrawCalled);
            assertEquals(10, economy.lastWithdraw, 1e-9);
        }

        @Test
        @DisplayName("reports failure when the backend declined, even though has() said yes")
        void declinedTransaction() {
            // This is the race: has() answers yes, the withdrawal still fails.
            FakeEconomy economy = new FakeEconomy(true, false);
            assertFalse(Money.take(economy, PLAYER, 10),
                    "a failed withdrawal must never read as a payment");
            assertTrue(economy.withdrawCalled);
        }

        @Test
        @DisplayName("does not withdraw when the balance is short")
        void shortBalance() {
            FakeEconomy economy = new FakeEconomy(false, true);
            assertFalse(Money.take(economy, PLAYER, 10));
            assertFalse(economy.withdrawCalled, "nothing should be withdrawn");
        }

        @Test
        @DisplayName("treats a null response as a failure")
        void nullResponse() {
            FakeEconomy economy = new FakeEconomy(true, true, true);
            assertFalse(Money.take(economy, PLAYER, 10));
        }

        @Test
        @DisplayName("does not withdraw without an economy")
        void noEconomy() {
            assertFalse(Money.take(null, PLAYER, 10));
        }

        @ParameterizedTest(name = "[{index}] amount={0}")
        @ValueSource(doubles = {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
        @DisplayName("rejects non-finite amounts without calling the backend")
        void rejectsNonFinite(double amount) {
            FakeEconomy economy = new FakeEconomy(true, true);
            assertFalse(Money.take(economy, PLAYER, amount));
            assertFalse(economy.withdrawCalled);
        }

        @ParameterizedTest(name = "[{index}] amount={0}")
        @ValueSource(doubles = {0, -1, -0.01})
        @DisplayName("takes nothing for a non-positive amount and still reports success")
        void nonPositiveIsNoOp(double amount) {
            // Documented contract: there is nothing to take, so the caller may proceed.
            FakeEconomy economy = new FakeEconomy(true, true);
            assertTrue(Money.take(economy, PLAYER, amount));
            assertFalse(economy.withdrawCalled);
        }
    }

    /* ------------------------------------------------------------------ */
    /* give                                                                */
    /* ------------------------------------------------------------------ */

    @Nested
    @DisplayName("give")
    class Give {

        @Test
        @DisplayName("reports success only when the backend confirmed it")
        void successOnlyWhenConfirmed() {
            FakeEconomy economy = new FakeEconomy(true, true);
            assertTrue(Money.give(economy, PLAYER, 10));
            assertTrue(economy.depositCalled);
            assertEquals(10, economy.lastDeposit, 1e-9);
        }

        @Test
        @DisplayName("reports a declined deposit as a failure")
        void declinedDeposit() {
            FakeEconomy economy = new FakeEconomy(true, false);
            assertFalse(Money.give(economy, PLAYER, 10));
        }

        @Test
        @DisplayName("treats a null response as a failure")
        void nullResponse() {
            FakeEconomy economy = new FakeEconomy(true, true, true);
            assertFalse(Money.give(economy, PLAYER, 10));
        }

        @Test
        @DisplayName("does not deposit without an economy")
        void noEconomy() {
            assertFalse(Money.give(null, PLAYER, 10));
        }

        @ParameterizedTest(name = "[{index}] amount={0}")
        @ValueSource(doubles = {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
        @DisplayName("rejects non-finite amounts without calling the backend")
        void rejectsNonFinite(double amount) {
            FakeEconomy economy = new FakeEconomy(true, true);
            assertFalse(Money.give(economy, PLAYER, amount));
            assertFalse(economy.depositCalled);
        }

        @ParameterizedTest(name = "[{index}] amount={0}")
        @ValueSource(doubles = {0, -1})
        @DisplayName("pays nothing for a non-positive amount and still reports success")
        void nonPositiveIsNoOp(double amount) {
            FakeEconomy economy = new FakeEconomy(true, true);
            assertTrue(Money.give(economy, PLAYER, amount));
            assertFalse(economy.depositCalled);
        }
    }
}
