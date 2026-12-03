package dev.rollout.core;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;

/**
 * The flag data model, as stored by the server and sent to SDKs (JSON). {@code version} goes up by one on every change,
 * deletion included, so an SDK can ignore an update older than what it has.
 */
public final class Model {

    private Model() {}

    /**
     * A flag. When {@code on} is false, everyone gets {@code offVariation}. Otherwise, in order: individual targets,
     * then the first matching rule, then {@code fallthrough}.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Flag(
            String key,
            String salt,
            boolean on,
            List<Object> variations,
            int offVariation,
            List<Target> targets,
            List<Rule> rules,
            Serve fallthrough,
            long version) {

        public Flag {
            targets = targets == null ? List.of() : List.copyOf(targets);
            rules = rules == null ? List.of() : List.copyOf(rules);
            variations = variations == null ? List.of() : List.copyOf(variations);
            salt = salt == null || salt.isEmpty() ? key : salt;
        }

        public Flag withVersion(long newVersion) {
            return new Flag(key, salt, on, variations, offVariation, targets, rules, fallthrough, newVersion);
        }

        public Flag withFallthrough(Serve serve) {
            return new Flag(key, salt, on, variations, offVariation, targets, rules, serve, version);
        }
    }

    /** These context keys always get this variation. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Target(int variation, List<String> keys) {
        public Target {
            keys = keys == null ? List.of() : List.copyOf(keys);
        }
    }

    /** All clauses must match (AND); then {@code serve} decides the variation. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Rule(String id, List<Clause> clauses, Serve serve) {
        public Rule {
            clauses = clauses == null ? List.of() : List.copyOf(clauses);
        }
    }

    /**
     * {@code attribute op values}: matches if the attribute matches any of the values (OR). For a list attribute, any
     * element may match. {@code negate} inverts the result. For {@code segmentMatch}, the values are segment keys.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Clause(String attribute, Op op, List<Object> values, boolean negate) {
        public Clause {
            values = values == null ? List.of() : List.copyOf(values);
        }
    }

    public enum Op {
        in,
        startsWith,
        endsWith,
        contains,
        matches,
        lessThan,
        lessThanOrEqual,
        greaterThan,
        greaterThanOrEqual,
        semVerEqual,
        semVerLessThan,
        semVerGreaterThan,
        segmentMatch
    }

    /** Either one variation for everyone, or a percentage split (weights in basis points, summing to 10,000). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Serve(Integer variation, List<WeightedVariation> rollout, String bucketBy) {
        public Serve {
            rollout = rollout == null ? List.of() : List.copyOf(rollout);
            bucketBy = bucketBy == null || bucketBy.isEmpty() ? "key" : bucketBy;
        }

        public static Serve variation(int variation) {
            return new Serve(variation, null, null);
        }

        public static Serve rollout(List<WeightedVariation> split) {
            return new Serve(null, split, null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WeightedVariation(int variation, int weight) {}

    /** A reusable group of contexts: explicit includes and excludes, plus rules (any rule matching includes). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Segment(
            String key, List<String> included, List<String> excluded, List<SegmentRule> rules, long version) {
        public Segment {
            included = included == null ? List.of() : List.copyOf(included);
            excluded = excluded == null ? List.of() : List.copyOf(excluded);
            rules = rules == null ? List.of() : List.copyOf(rules);
        }

        public Segment withVersion(long newVersion) {
            return new Segment(key, included, excluded, rules, newVersion);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SegmentRule(List<Clause> clauses) {
        public SegmentRule {
            clauses = clauses == null ? List.of() : List.copyOf(clauses);
        }
    }
}
