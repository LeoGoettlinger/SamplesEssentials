package su.samplecraft.essentials.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.function.IntToDoubleFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers {@link JobProgress}, the experience bookkeeping behind every job.
 *
 * <p>The regression this locks down: a non-finite award used to be added to the stored
 * total, and because NaN loses every comparison the level-up loop then never fired
 * again for that player and job. The total is persisted, so the character was stuck.
 */
class JobProgressTest {

    /** Linear requirement, so the arithmetic in each test is easy to follow. */
    private static final IntToDoubleFunction TEN_PER_LEVEL = level -> 10.0;

    private static double[] state(double level, double experience) {
        return new double[]{level, experience};
    }

    /* ------------------------------------------------------------------ */
    /* normal level-ups                                                    */
    /* ------------------------------------------------------------------ */

    @Nested
    @DisplayName("award")
    class Awarding {

        @Test
        @DisplayName("collects experience without levelling up")
        void collectsOnly() {
            double[] state = state(1, 0);
            int gained = JobProgress.award(state, 5, TEN_PER_LEVEL);
            assertEquals(0, gained);
            assertEquals(1, state[0], 1e-9);
            assertEquals(5, state[1], 1e-9);
        }

        @Test
        @DisplayName("levels up once and keeps the remainder")
        void oneLevel() {
            double[] state = state(1, 0);
            int gained = JobProgress.award(state, 12, TEN_PER_LEVEL);
            assertEquals(1, gained);
            assertEquals(2, state[0], 1e-9);
            assertEquals(2, state[1], 1e-9);
        }

        @Test
        @DisplayName("levels up several times from one award")
        void manyLevels() {
            double[] state = state(1, 0);
            int gained = JobProgress.award(state, 35, TEN_PER_LEVEL);
            assertEquals(3, gained);
            assertEquals(4, state[0], 1e-9);
            assertEquals(5, state[1], 1e-9);
        }

        @Test
        @DisplayName("lands exactly on the requirement")
        void exactRequirement() {
            double[] state = state(1, 0);
            int gained = JobProgress.award(state, 10, TEN_PER_LEVEL);
            assertEquals(1, gained);
            assertEquals(2, state[0], 1e-9);
            assertEquals(0, state[1], 1e-9);
        }

        @Test
        @DisplayName("continues from experience that was already collected")
        void continuesFromStoredExperience() {
            double[] state = state(1, 8);
            int gained = JobProgress.award(state, 5, TEN_PER_LEVEL);
            assertEquals(1, gained, "8 + 5 crosses the 10 needed for level 2");
            assertEquals(2, state[0], 1e-9);
            assertEquals(3, state[1], 1e-9);
        }

        @Test
        @DisplayName("uses the requirement of the level being entered")
        void usesPerLevelRequirement() {
            // Level 2 needs 20, level 3 needs 30.
            IntToDoubleFunction rising = level -> level * 10.0;
            double[] state = state(1, 0);
            int gained = JobProgress.award(state, 25, rising);
            assertEquals(1, gained, "25 reaches level 2 (20) but not level 3 (30)");
            assertEquals(2, state[0], 1e-9);
            assertEquals(5, state[1], 1e-9);
        }
    }

    /* ------------------------------------------------------------------ */
    /* the regression                                                      */
    /* ------------------------------------------------------------------ */

    @Nested
    @DisplayName("non-finite awards")
    class NonFinite {

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(doubles = {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
        @DisplayName("are refused and leave the stored total untouched")
        void refused(double award) {
            double[] state = state(1, 4);
            int gained = JobProgress.award(state, award, TEN_PER_LEVEL);
            assertEquals(0, gained);
            assertEquals(1, state[0], 1e-9, "level must not move");
            assertEquals(4, state[1], 1e-9, "experience must not be touched");
        }

        @Test
        @DisplayName("a NaN total that is already stored gets repaired, not extended")
        void poisonedStateIsRepaired() {
            // The shape an unpatched server would have persisted. Adding to it can never
            // recover it, so the stored experience is reset instead of staying a trap.
            double[] state = state(3, Double.NaN);
            assertFalse(JobProgress.isSane(state));
            int gained = JobProgress.award(state, 5, TEN_PER_LEVEL);
            assertEquals(0, gained, "the reset total is below the first requirement");
            assertTrue(JobProgress.isSane(state), "state must be usable again");
            assertEquals(1, state[0], 1e-9);
            assertEquals(5, state[1], 1e-9);
        }

        @Test
        @DisplayName("a NaN level is repaired as well")
        void poisonedLevelIsRepaired() {
            double[] state = state(Double.NaN, 40);
            JobProgress.award(state, 1, TEN_PER_LEVEL);
            assertTrue(JobProgress.isSane(state));
            assertEquals(1, state[0], 1e-9);
        }
    }

    /* ------------------------------------------------------------------ */
    /* hostile requirements                                                */
    /* ------------------------------------------------------------------ */

    @Nested
    @DisplayName("requirement equations")
    class Requirements {

        @Test
        @DisplayName("a zero requirement does not loop forever")
        void zeroRequirementTerminates() {
            double[] state = state(1, 0);
            int gained = JobProgress.award(state, 10, level -> 0.0);
            assertEquals(0, gained, "a requirement of zero is not usable, the loop stops");
            assertEquals(1, state[0], 1e-9);
        }

        @Test
        @DisplayName("a NaN requirement does not loop forever")
        void nanRequirementTerminates() {
            double[] state = state(1, 0);
            int gained = JobProgress.award(state, 10, level -> Double.NaN);
            assertEquals(0, gained);
            assertEquals(1, state[0], 1e-9);
        }

        @Test
        @DisplayName("an infinite requirement does not loop forever")
        void infiniteRequirementTerminates() {
            double[] state = state(1, 0);
            int gained = JobProgress.award(state, 10, level -> Double.POSITIVE_INFINITY);
            assertEquals(0, gained);
            assertEquals(1, state[0], 1e-9);
        }

        @Test
        @DisplayName("a tiny requirement is still bounded")
        void tinyRequirementIsBounded() {
            // A misconfigured equation could otherwise level a player thousands of times
            // inside one main-thread tick.
            double[] state = state(1, 0);
            int gained = JobProgress.award(state, 1_000_000, level -> 0.001);
            assertTrue(gained <= 1000, "gained " + gained + " levels, the loop is not bounded");
        }
    }

    /* ------------------------------------------------------------------ */
    /* guards                                                              */
    /* ------------------------------------------------------------------ */

    @Nested
    @DisplayName("guards")
    class Guards {

        @ParameterizedTest(name = "[{index}] award={0}")
        @ValueSource(doubles = {0, -1, -0.5})
        @DisplayName("a non-positive award does nothing and reports no level")
        void nonPositiveAward(double award) {
            double[] state = state(5, 3);
            assertEquals(0, JobProgress.award(state, award, TEN_PER_LEVEL));
            assertEquals(5, state[0], 1e-9);
            assertEquals(3, state[1], 1e-9);
        }

        @Test
        @DisplayName("a null state is ignored instead of throwing")
        void nullState() {
            assertEquals(0, JobProgress.award(null, 10, TEN_PER_LEVEL));
        }

        @Test
        @DisplayName("a state array that is too short is ignored")
        void shortState() {
            assertEquals(0, JobProgress.award(new double[]{1}, 10, TEN_PER_LEVEL));
        }

        @Test
        @DisplayName("a null requirement is ignored")
        void nullRequirement() {
            double[] state = state(1, 0);
            assertEquals(0, JobProgress.award(state, 10, null));
            assertEquals(1, state[0], 1e-9, "the level must not move");
            assertEquals(0, state[1], 1e-9, "nothing may be added without a requirement");
        }
    }

    /* ------------------------------------------------------------------ */
    /* isSane                                                              */
    /* ------------------------------------------------------------------ */

    @Nested
    @DisplayName("isSane")
    class Sanity {

        @Test
        @DisplayName("accepts a normal pair")
        void acceptsNormal() {
            assertTrue(JobProgress.isSane(state(1, 0)));
            assertTrue(JobProgress.isSane(state(7, 99.5)));
        }

        @ParameterizedTest(name = "[{index}] level={0}")
        @ValueSource(doubles = {Double.NaN, Double.POSITIVE_INFINITY, 0, -1, 0.5})
        @DisplayName("rejects an unusable level")
        void rejectsBadLevel(double level) {
            assertFalse(JobProgress.isSane(state(level, 0)));
        }

        @ParameterizedTest(name = "[{index}] experience={0}")
        @ValueSource(doubles = {Double.NaN, Double.POSITIVE_INFINITY, -1})
        @DisplayName("rejects an unusable experience total")
        void rejectsBadExperience(double experience) {
            assertFalse(JobProgress.isSane(state(1, experience)));
        }

        @Test
        @DisplayName("rejects null and a short array")
        void rejectsMissing() {
            assertFalse(JobProgress.isSane(null));
            assertFalse(JobProgress.isSane(new double[]{1}));
        }
    }
}
