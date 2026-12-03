package dev.rollout.server.guard;

import dev.rollout.stats.Comparison;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/** Where a flag's guarded rollout stands, as stored and as the dashboard shows it. */
public record RolloutState(
        String flag,
        RolloutSpec spec,
        Status status,
        int stage,
        OffsetDateTime startedAt,
        OffsetDateTime stageStartedAt,
        OffsetDateTime finishedAt,
        String lastDecision,
        Map<String, Evidence> evidence) {

    public enum Status {
        RUNNING,
        COMPLETED,
        ROLLED_BACK,
        ABORTED
    }

    /**
     * The comparison behind the last decision for one guard metric: new variation minus old, with its always-valid
     * interval. Null bounds mean there is not enough data yet.
     */
    public record Evidence(Double difference, Double lower, Double upper, long nNew, long nOld) {
        static Evidence of(Comparison c) {
            return new Evidence(
                    finite(c.difference()), finite(c.lower()), finite(c.upper()), c.nTreatment(), c.nControl());
        }

        private static Double finite(double v) {
            return Double.isFinite(v) ? v : null;
        }
    }

    static Map<String, Evidence> evidence(Map<String, Comparison> comparisons) {
        Map<String, Evidence> out = new LinkedHashMap<>();
        comparisons.forEach((metric, c) -> out.put(metric, Evidence.of(c)));
        return out;
    }

    RolloutState next(int newStage, OffsetDateTime now, String decision, Map<String, Evidence> newEvidence) {
        return new RolloutState(flag, spec, status, newStage, startedAt, now, null, decision, newEvidence);
    }

    RolloutState waiting(String decision, Map<String, Evidence> newEvidence) {
        return new RolloutState(flag, spec, status, stage, startedAt, stageStartedAt, null, decision, newEvidence);
    }

    RolloutState finished(Status end, OffsetDateTime now, String decision, Map<String, Evidence> newEvidence) {
        return new RolloutState(flag, spec, end, stage, startedAt, stageStartedAt, now, decision, newEvidence);
    }
}
