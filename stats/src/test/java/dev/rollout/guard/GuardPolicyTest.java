package dev.rollout.guard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.rollout.guard.GuardPolicy.Observation;
import dev.rollout.stats.Moments;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class GuardPolicyTest {

    private static final Plan PLAN = new Plan(
            List.of(
                    new Plan.Stage(100, Duration.ofMinutes(5), 1000),
                    new Plan.Stage(1000, Duration.ofMinutes(5), 2000),
                    new Plan.Stage(5000, Duration.ofMinutes(5), 5000)),
            List.of(new Plan.Guard("error", true, 0), new Plan.Guard("conversion", false, 0.005)),
            0.05);

    private static Moments rate(long n, long events) {
        return new Moments(n, events, events);
    }

    private static Map<String, Observation> data(Moments errorT, Moments errorC, Moments convT, Moments convC) {
        return Map.of("error", new Observation(errorT, errorC), "conversion", new Observation(convT, convC));
    }

    @Test
    void rollsBackAClearRegressionEvenBeforeTheStageIsDue() {
        Decision d = GuardPolicy.decide(
                PLAN,
                0,
                Duration.ofSeconds(30),
                data(rate(800, 40), rate(80_000, 800), rate(800, 80), rate(80_000, 8000)));
        assertThat(d).isInstanceOf(Decision.Rollback.class);
        assertThat(((Decision.Rollback) d).metric()).isEqualTo("error");
    }

    @Test
    void rollsBackWhenAHigherIsBetterMetricDrops() {
        Decision d = GuardPolicy.decide(
                PLAN,
                1,
                Duration.ofMinutes(1),
                data(rate(3000, 30), rate(27_000, 270), rate(3000, 150), rate(27_000, 2700)));
        assertThat(d)
                .isInstanceOfSatisfying(
                        Decision.Rollback.class,
                        rollback -> assertThat(rollback.metric()).isEqualTo("conversion"));
    }

    @Test
    void waitsUntilTheStageHasEnoughTimeAndData() {
        Map<String, Observation> healthy =
                data(rate(1500, 15), rate(150_000, 1500), rate(1500, 150), rate(150_000, 15_000));
        assertThat(GuardPolicy.decide(PLAN, 0, Duration.ofMinutes(4), healthy)).isInstanceOf(Decision.Wait.class);
        assertThat(GuardPolicy.decide(PLAN, 0, Duration.ofMinutes(5), healthy)).isEqualTo(new Decision.Advance(1));
        Map<String, Observation> few = data(rate(500, 5), rate(50_000, 500), rate(500, 50), rate(50_000, 5000));
        assertThat(GuardPolicy.decide(PLAN, 0, Duration.ofHours(1), few)).isInstanceOf(Decision.Wait.class);
    }

    @Test
    void completesAfterTheLastStage() {
        Map<String, Observation> healthy = data(rate(6000, 60), rate(6000, 60), rate(6000, 600), rate(6000, 600));
        assertThat(GuardPolicy.decide(PLAN, 2, Duration.ofMinutes(6), healthy)).isEqualTo(new Decision.Complete());
    }

    @Test
    void toleratesDegradationWithinTheTolerance() {
        // Conversion 9.8 % vs 10 %: worse, but inside the 0.5-point tolerance, even with lots of data.
        Map<String, Observation> slightlyWorse =
                data(rate(400_000, 4000), rate(400_000, 4000), rate(400_000, 39_200), rate(400_000, 40_000));
        assertThat(GuardPolicy.decide(PLAN, 2, Duration.ofMinutes(6), slightlyWorse))
                .isEqualTo(new Decision.Complete());
    }

    @Test
    void rejectsPlansThatMakeNoSense() {
        var stage = new Plan.Stage(500, Duration.ZERO, 100);
        var guard = new Plan.Guard("error", true, 0);
        assertThatThrownBy(() -> new Plan(List.of(stage, stage), List.of(guard), 0.05))
                .hasMessageContaining("increase");
        assertThatThrownBy(() -> new Plan(List.of(new Plan.Stage(10_000, Duration.ZERO, 100)), List.of(guard), 0.05))
                .hasMessageContaining("100 %");
        assertThatThrownBy(() -> new Plan(List.of(stage), List.of(), 0.05)).hasMessageContaining("guard");
    }

    /**
     * A good release checked every 1,000 events through every stage: the false-rollback rate over the whole rollout
     * must stay under α, even though the policy is consulted hundreds of times per rollout.
     */
    @Test
    void goodReleasesAreRarelyRolledBack() {
        Plan plan = new Plan(
                List.of(
                        new Plan.Stage(100, Duration.ZERO, 300),
                        new Plan.Stage(1000, Duration.ZERO, 1000),
                        new Plan.Stage(5000, Duration.ZERO, 3000)),
                List.of(new Plan.Guard("error", true, 0)),
                0.05);
        Random r = new Random(7);
        int runs = 300;
        int rolledBack = 0;
        for (int run = 0; run < runs; run++) {
            rolledBack += rollbackStage(plan, r, 0.02, 0.02) >= 0 ? 1 : 0;
        }
        assertThat(rolledBack / (double) runs).isLessThan(0.05);
    }

    @Test
    void badReleasesAreCaughtAtTheFirstStage() {
        Plan plan = new Plan(
                List.of(new Plan.Stage(100, Duration.ZERO, 300), new Plan.Stage(1000, Duration.ZERO, 1000)),
                List.of(new Plan.Guard("error", true, 0)),
                0.05);
        Random r = new Random(8);
        int caughtAtFirst = 0;
        for (int run = 0; run < 100; run++) {
            caughtAtFirst += rollbackStage(plan, r, 0.02, 0.10) == 0 ? 1 : 0;
        }
        assertThat(caughtAtFirst).isGreaterThanOrEqualTo(90);
    }

    /**
     * The stage at which the rollout was rolled back, or -1 if it completed. Events arrive one at a time and the policy
     * is asked every 1,000 events, as a controller polling every few seconds would.
     */
    private static int rollbackStage(Plan plan, Random r, double oldRate, double newRate) {
        for (int stage = 0; stage < plan.stages().size(); stage++) {
            double share = plan.stages().get(stage).percent() / 10_000.0;
            Moments t = Moments.EMPTY;
            Moments c = Moments.EMPTY;
            for (int event = 1; ; event++) {
                if (r.nextDouble() < share) t = t.add(r.nextDouble() < newRate ? 1 : 0);
                else c = c.add(r.nextDouble() < oldRate ? 1 : 0);
                if (event % 1000 == 0) {
                    Decision d = GuardPolicy.decide(plan, stage, Duration.ZERO, Map.of("error", new Observation(t, c)));
                    if (d instanceof Decision.Rollback) return stage;
                    if (!(d instanceof Decision.Wait)) break;
                }
            }
        }
        return -1;
    }
}
