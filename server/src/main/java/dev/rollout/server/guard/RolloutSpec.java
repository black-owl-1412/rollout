package dev.rollout.server.guard;

import dev.rollout.guard.Plan;
import java.util.List;

/**
 * A guarded rollout as requested through the API: move users from variation {@code from} to {@code to} in stages,
 * while the guard metrics are not worse for {@code to}.
 */
public record RolloutSpec(int from, int to, List<Plan.Stage> stages, List<Plan.Guard> guards, double alpha) {

    public RolloutSpec {
        if (from == to) throw new IllegalArgumentException("from and to must be different variations");
        if (alpha == 0) alpha = 0.05;
        new Plan(stages, guards, alpha); // fails with a readable message if the plan makes no sense
    }

    public Plan plan() {
        return new Plan(stages, guards, alpha);
    }
}
