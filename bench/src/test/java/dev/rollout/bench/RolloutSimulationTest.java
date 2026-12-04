package dev.rollout.bench;

import static org.assertj.core.api.Assertions.assertThat;

import dev.rollout.bench.RolloutSimulation.Guard;
import dev.rollout.bench.RolloutSimulation.Summary;
import org.junit.jupiter.api.Test;

/** The README's claims about the simulation, on fewer runs. */
class RolloutSimulationTest {

    @Test
    void aBadReleaseIsStoppedAtTheFirstStage() {
        Summary guarded = RolloutSimulation.summarize(Guard.SEQUENTIAL, 0.05, 40);
        Summary unguarded = RolloutSimulation.summarize(Guard.NONE, 0.05, 40);
        assertThat(guarded.rolledBack()).isEqualTo(40);
        assertThat(guarded.stoppedAt()[0]).isEqualTo(40);
        assertThat(guarded.p95Exposed()).isLessThan(1_000);
        assertThat(unguarded.rolledBack()).isZero();
        assertThat(unguarded.medianExposed()).isGreaterThan(99_000);
    }

    @Test
    void theMixtureCatchesALargeHarmSoonerThanOneTau2() {
        Summary mixture = RolloutSimulation.summarize(Guard.SEQUENTIAL, 0.10, 40);
        Summary oneTau2 = RolloutSimulation.summarize(Guard.ONE_TAU2, 0.10, 40);
        assertThat(mixture.medianExposed()).isLessThan(oneTau2.medianExposed() / 2);
    }

    @Test
    void checkingAFixedHorizonTestThisOftenRollsBackSoundReleases() {
        Summary sequential = RolloutSimulation.summarize(Guard.SEQUENTIAL, 0.01, 200);
        Summary zTest = RolloutSimulation.summarize(Guard.Z_TEST, 0.01, 200);
        assertThat(sequential.rolledBackShare()).isLessThan(RolloutSimulation.PLAN.alpha());
        assertThat(zTest.rolledBackShare()).isGreaterThan(RolloutSimulation.PLAN.alpha());
    }
}
