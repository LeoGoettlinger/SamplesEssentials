package su.samplecraft.essentials.util;

/**
 * Guards around the two small arithmetic evaluators used for configurable formulas
 * ({@code level_equation} in jobs, {@code level_xp_formula} in level tools).
 *
 * <p>Both evaluators walk the expression by hand and divide as they go. That means the
 * two results that break every later comparison do not throw and are never caught:
 * <ul>
 *   <li>a zero divisor gives {@code Infinity},</li>
 *   <li>{@code 0/0} gives {@code NaN}.</li>
 * </ul>
 * A NaN or infinite requirement makes {@code collected >= needed} false forever, so the
 * player stops levelling with no error anywhere in the log. A requirement of zero is the
 * mirror image: the level loop keeps subtracting nothing and can walk a player to the
 * maximum level inside one tick, paying out every reward on the way.
 *
 * <p>This class holds the one rule that decides whether an evaluated requirement may be
 * used, so both modules apply the same answer.
 */
public final class Requirements {

    private Requirements() {
    }

    /**
     * Whether an evaluated requirement can be used for levelling.
     *
     * <p>A requirement has to be a finite, strictly positive amount. Everything else
     * either blocks the level loop or makes it unroll it in one step.
     */
    public static boolean isUsable(double needed) {
        return Double.isFinite(needed) && needed > 0;
    }

    /**
     * Returns the requirement when it is usable, otherwise the fallback.
     *
     * <p>The caller decides whether to log; keeping this side-effect free makes it
     * testable.
     */
    public static double orFallback(double needed, double fallback) {
        return isUsable(needed) ? needed : fallback;
    }
}
