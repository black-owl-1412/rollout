package dev.rollout.guard;

import java.time.Duration;
import java.util.List;

/**
 * A guarded rollout: the stages the new variation goes through, and the metrics that must not get worse.
 *
 * <p>{@code alpha} is the probability of rolling back a release that is in fact fine, over the whole rollout. It is
 * split evenly over every (stage, guard) test, each of which is a sequential test checked continuously.
 */
public record Plan(List<Stage> stages, List<Guard> guards, double alpha) {

    /** {@code weight}: the share of users on the new variation, out of 10,000 like rollout weights (500 = 5 %). */
    public record Stage(int weight, Duration minDuration, long minSamples) {
        public Stage {
            minDuration = minDuration == null ? Duration.ZERO : minDuration;
        }
    }

    /**
     * A metric that must not degrade. {@code tolerance} is the degradation accepted before rolling back, in the metric's
     * units (0.002 = 0.2 percentage points of error rate).
     */
    public record Guard(String metric, boolean higherIsWorse, double tolerance) {}

    public Plan {
        if (stages == null || guards == null || stages.isEmpty() || guards.isEmpty()) {
            throw new IllegalArgumentException("a guarded rollout needs at least one stage and one guard");
        }
        stages = List.copyOf(stages);
        guards = List.copyOf(guards);
        int previous = 0;
        for (Stage s : stages) {
            if (s.weight() <= previous || s.weight() >= 10_000) {
                throw new IllegalArgumentException(
                        "stages must increase and stay below 100 % (the last step to 100 % is automatic)");
            }
            if (s.minSamples() < 2 || s.minDuration().isNegative()) {
                throw new IllegalArgumentException("each stage needs at least 2 samples and a non-negative duration");
            }
            previous = s.weight();
        }
        if (!(alpha > 0 && alpha < 0.5)) {
            throw new IllegalArgumentException("alpha must be between 0 and 0.5");
        }
    }

    public double alphaPerTest() {
        return alpha / (stages.size() * guards.size());
    }
}
