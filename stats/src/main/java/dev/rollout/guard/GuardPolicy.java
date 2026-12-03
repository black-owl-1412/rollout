package dev.rollout.guard;

import dev.rollout.stats.Comparison;
import dev.rollout.stats.Moments;
import dev.rollout.stats.Sequential;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Decides, from one stage's data, whether to roll back, advance or wait. Pure: the server's controller and the
 * simulations call the same code.
 *
 * <p>Harm is checked on every call, from the first event: because the test is sequential, checking every few seconds
 * does not raise the false-rollback rate. Advancing needs the stage's minimum duration and sample size, so a stage
 * cannot be passed on too little evidence.
 */
public final class GuardPolicy {

    private GuardPolicy() {}

    /** Per guard metric, the stage's data for users on the new variation and on the old one. */
    public record Observation(Moments treatment, Moments control) {
        public static final Observation EMPTY = new Observation(Moments.EMPTY, Moments.EMPTY);
    }

    public static Decision decide(Plan plan, int stageIndex, Duration elapsed, Map<String, Observation> data) {
        Plan.Stage stage = plan.stages().get(stageIndex);
        Map<String, Comparison> evidence = evidence(plan, stageIndex, data);
        long fewest = Long.MAX_VALUE;
        for (Plan.Guard guard : plan.guards()) {
            Comparison c = evidence.get(guard.metric());
            boolean harmful = guard.higherIsWorse() ? c.lower() > guard.tolerance() : c.upper() < -guard.tolerance();
            if (harmful) {
                return new Decision.Rollback(guard.metric(), c);
            }
            fewest = Math.min(fewest, c.nTreatment());
        }
        if (fewest < stage.minSamples() || elapsed.compareTo(stage.minDuration()) < 0) {
            return new Decision.Wait("stage " + (stageIndex + 1) + ": " + fewest + " of " + stage.minSamples()
                    + " samples on the new variation, " + minutes(elapsed) + " of " + minutes(stage.minDuration()));
        }
        return stageIndex + 1 < plan.stages().size() ? new Decision.Advance(stageIndex + 1) : new Decision.Complete();
    }

    /** Per guard metric, the comparison the decision is based on (new variation minus old). */
    public static Map<String, Comparison> evidence(Plan plan, int stageIndex, Map<String, Observation> data) {
        Map<String, Comparison> out = new LinkedHashMap<>();
        for (Plan.Guard guard : plan.guards()) {
            Observation o = data.getOrDefault(guard.metric(), Observation.EMPTY);
            out.put(guard.metric(), compare(o, plan.stages().get(stageIndex), plan.alphaPerTest()));
        }
        return out;
    }

    private static String minutes(Duration d) {
        return d.toMinutes() + " min " + d.toSecondsPart() + " s";
    }

    /**
     * The sequential comparison, with τ² tuned for the stage's planned sample sizes: minSamples on the new variation
     * and the matching number on the old one, at the variance seen so far in both arms together.
     */
    static Comparison compare(Observation o, Plan.Stage stage, double alpha) {
        double pooledVariance = o.treatment().plus(o.control()).variance();
        if (!(pooledVariance > 0)) {
            return Sequential.compare(o.treatment(), o.control(), alpha, 1); // too little data: no evidence either way
        }
        double share = stage.weight() / 10_000.0;
        double plannedTreatment = stage.minSamples();
        double plannedControl = stage.minSamples() * (1 - share) / share;
        double plannedVariance = pooledVariance * (1 / plannedTreatment + 1 / plannedControl);
        return Sequential.compare(o.treatment(), o.control(), alpha, Sequential.tunedTau2(alpha, plannedVariance));
    }
}
