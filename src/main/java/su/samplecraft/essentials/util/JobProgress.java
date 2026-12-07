package su.samplecraft.essentials.util;

import java.util.function.IntToDoubleFunction;

/**
 * The experience bookkeeping of a job, without a server, a player or a Bukkit type.
 *
 * <p>This exists because the arithmetic has already been wrong once in a way that
 * nothing would report: a {@code NaN} experience award was added to the stored total,
 * after which the level-up loop never fired again for that player and job. The value
 * was persisted, so the damage outlived the session and no log line pointed at it.
 *
 * <p>The stored form is the same pair the module keeps: {@code state[0]} is the level
 * (1-based) and {@code state[1]} is the experience collected towards the next one.
 */
public final class JobProgress {

    /** Level a job starts at. */
    public static final int FIRST_LEVEL = 1;

    private JobProgress() {
    }

    /**
     * Adds experience and applies every level-up it earns.
     *
     * @param state        the stored pair, modified in place
     * @param experience   the amount to add
     * @param requirement  experience needed to reach level {@code n}, given {@code n}
     * @return how many levels were gained
     */
    public static int award(double[] state, double experience, IntToDoubleFunction requirement) {
        if (state == null || state.length < 2 || requirement == null) {
            return 0;
        }
        // A non-finite award would be added to the total and then never satisfy the
        // level check again. Refusing it keeps a bad award from being permanent.
        if (!Double.isFinite(experience) || experience <= 0) {
            return 0;
        }
        // A state that is already poisoned cannot be recovered by adding to it, but it
        // can be repaired: the stored experience is meaningless, so it is reset rather
        // than left to block every future level-up.
        if (!Double.isFinite(state[0]) || !Double.isFinite(state[1])) {
            state[0] = FIRST_LEVEL;
            state[1] = 0;
        }
        state[1] += experience;
        int gained = 0;
        // Bounded: a requirement of zero or a NaN requirement would otherwise loop
        // forever. Neither is meant to happen, but this loop runs on the main thread.
        while (gained < 1000) {
            int nextLevel = (int) state[0] + 1;
            double needed = requirement.applyAsDouble(nextLevel);
            if (!Requirements.isUsable(needed)) {
                break;
            }
            if (state[1] < needed) {
                break;
            }
            state[1] -= needed;
            state[0] += 1;
            gained++;
        }
        return gained;
    }

    /** Whether a stored pair is in a shape the rest of the module can use. */
    public static boolean isSane(double[] state) {
        return state != null
                && state.length >= 2
                && Double.isFinite(state[0])
                && Double.isFinite(state[1])
                && state[0] >= FIRST_LEVEL
                && state[1] >= 0;
    }
}
