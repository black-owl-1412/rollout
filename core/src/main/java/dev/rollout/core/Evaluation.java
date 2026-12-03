package dev.rollout.core;

/**
 * The result of evaluating a flag for a context, with the reason, so a dashboard or a log can say why someone got a
 * variation. {@code bucket} is set when a percentage rollout decided it.
 */
public record Evaluation(Object value, Integer variation, Reason reason, String ruleId, Integer bucket, String error) {

    public enum Reason {
        OFF,
        TARGET,
        RULE_MATCH,
        FALLTHROUGH,
        ERROR
    }

    static Evaluation of(Object value, int variation, Reason reason, String ruleId, Integer bucket) {
        return new Evaluation(value, variation, reason, ruleId, bucket, null);
    }

    static Evaluation error(Object defaultValue, String message) {
        return new Evaluation(defaultValue, null, Reason.ERROR, null, null, message);
    }
}
