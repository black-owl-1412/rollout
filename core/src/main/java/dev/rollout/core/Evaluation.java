package dev.rollout.core;

/**
 * The result of evaluating a flag for a context: the value, and why. {@code flagKey} and {@code flagVersion} say which
 * flag version decided it, so metrics can be credited to the variation the user really got. {@code bucket} is set
 * when a percentage rollout decided it; {@code error} when the reason is ERROR.
 */
public record Evaluation(
        String flagKey,
        long flagVersion,
        Object value,
        Integer variation,
        Reason reason,
        String ruleId,
        Integer bucket,
        String error) {

    public enum Reason {
        OFF,
        TARGET,
        RULE_MATCH,
        FALLTHROUGH,
        ERROR
    }

    /** True if the variation came from the fallthrough's percentage split: the users an experiment compares. */
    public boolean inExperiment() {
        return reason == Reason.FALLTHROUGH && bucket != null;
    }

    static Evaluation of(Model.Flag flag, Object value, int variation, Reason reason, String ruleId, Integer bucket) {
        return new Evaluation(flag.key(), flag.version(), value, variation, reason, ruleId, bucket, null);
    }

    public static Evaluation error(String flagKey, long flagVersion, Object defaultValue, String message) {
        return new Evaluation(flagKey, flagVersion, defaultValue, null, Reason.ERROR, null, null, message);
    }
}
