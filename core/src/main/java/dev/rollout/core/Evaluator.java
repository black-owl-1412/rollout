package dev.rollout.core;

import dev.rollout.core.Model.Clause;
import dev.rollout.core.Model.Flag;
import dev.rollout.core.Model.Rule;
import dev.rollout.core.Model.Segment;
import dev.rollout.core.Model.SegmentRule;
import dev.rollout.core.Model.Serve;
import dev.rollout.core.Model.Target;
import dev.rollout.core.Model.WeightedVariation;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Evaluates flags in memory. Never throws for bad data: a malformed flag gives the caller's default value with reason
 * ERROR, because a feature-flag bug must not take the application down.
 */
public final class Evaluator {

    /** A segment with its member lists as sets: a segment can list thousands of keys, checked on every evaluation. */
    private record Indexed(Segment segment, Set<String> included, Set<String> excluded) {}

    private final Map<String, Indexed> segments;
    private final Map<String, Pattern> patterns = new ConcurrentHashMap<>();
    /** Versions written in rules, parsed once. (A context's version is parsed on each evaluation.) */
    private final Map<String, Optional<SemVer>> versions = new ConcurrentHashMap<>();

    public Evaluator(Map<String, Segment> segments) {
        Map<String, Indexed> indexed = new HashMap<>();
        segments.forEach(
                (key, s) -> indexed.put(key, new Indexed(s, Set.copyOf(s.included()), Set.copyOf(s.excluded()))));
        this.segments = Map.copyOf(indexed);
    }

    public Evaluator() {
        this(Map.of());
    }

    public Evaluation evaluate(Flag flag, Context context, Object defaultValue) {
        if (flag == null) {
            return Evaluation.error(null, 0, defaultValue, "flag not found");
        }
        try {
            if (!flag.on()) {
                return serveIndex(flag, flag.offVariation(), Evaluation.Reason.OFF, null, null, defaultValue);
            }
            for (Target t : flag.targets()) {
                if (t.keys().contains(context.key())) {
                    return serveIndex(flag, t.variation(), Evaluation.Reason.TARGET, null, null, defaultValue);
                }
            }
            for (Rule rule : flag.rules()) {
                if (allMatch(rule.clauses(), context)) {
                    return serve(flag, rule.serve(), context, Evaluation.Reason.RULE_MATCH, rule.id(), defaultValue);
                }
            }
            return serve(flag, flag.fallthrough(), context, Evaluation.Reason.FALLTHROUGH, null, defaultValue);
        } catch (RuntimeException e) {
            return Evaluation.error(
                    flag.key(), flag.version(), defaultValue, "malformed flag " + flag.key() + ": " + e.getMessage());
        }
    }

    private Evaluation serve(
            Flag flag, Serve serve, Context context, Evaluation.Reason reason, String ruleId, Object defaultValue) {
        if (serve == null) {
            return Evaluation.error(
                    flag.key(), flag.version(), defaultValue, "flag " + flag.key() + " has nothing to serve");
        }
        if (serve.variation() != null) {
            return serveIndex(flag, serve.variation(), reason, ruleId, null, defaultValue);
        }
        Object by = context.get(serve.bucketBy());
        if (by == null) {
            return Evaluation.error(
                    flag.key(),
                    flag.version(),
                    defaultValue,
                    "context has no attribute " + serve.bucketBy() + " to bucket by in " + flag.key());
        }
        String text = Bucketing.text(by);
        if (text == null) {
            return Evaluation.error(
                    flag.key(),
                    flag.version(),
                    defaultValue,
                    "attribute " + serve.bucketBy() + " must be a string or an integer to bucket by in " + flag.key());
        }
        int bucket = Bucketing.bucket(flag.key(), flag.salt(), text);
        int cumulative = 0;
        for (WeightedVariation wv : serve.rollout()) {
            cumulative += wv.weight();
            if (bucket < cumulative) {
                return serveIndex(flag, wv.variation(), reason, ruleId, bucket, defaultValue);
            }
        }
        return Evaluation.error(
                flag.key(),
                flag.version(),
                defaultValue,
                "rollout weights of " + flag.key() + " do not add up to 10,000");
    }

    private static Evaluation serveIndex(
            Flag flag, int index, Evaluation.Reason reason, String ruleId, Integer bucket, Object defaultValue) {
        if (index < 0 || index >= flag.variations().size()) {
            return Evaluation.error(
                    flag.key(), flag.version(), defaultValue, "flag " + flag.key() + " has no variation " + index);
        }
        return Evaluation.of(flag, flag.variations().get(index), index, reason, ruleId, bucket);
    }

    private boolean allMatch(List<Clause> clauses, Context context) {
        for (Clause c : clauses) {
            if (!matches(c, context)) {
                return false;
            }
        }
        return true;
    }

    boolean matches(Clause clause, Context context) {
        boolean result = false;
        if (clause.op() == Model.Op.segmentMatch) {
            for (Object segment : clause.values()) {
                if (inSegment(String.valueOf(segment), context)) {
                    result = true;
                    break;
                }
            }
        } else {
            Object actual = context.get(clause.attribute());
            if (actual == null) {
                return false; // a missing attribute never matches, even negated
            }
            if (actual instanceof Collection<?> list) {
                for (Object element : list) {
                    if (matchesAnyValue(clause, element)) {
                        result = true;
                        break;
                    }
                }
            } else {
                result = matchesAnyValue(clause, actual);
            }
        }
        return clause.negate() != result;
    }

    private boolean matchesAnyValue(Clause clause, Object actual) {
        for (Object expected : clause.values()) {
            if (compare(clause.op(), actual, expected)) {
                return true;
            }
        }
        return false;
    }

    private boolean inSegment(String key, Context context) {
        Indexed s = segments.get(key);
        if (s == null) {
            throw new IllegalStateException("unknown segment " + key);
        }
        if (s.excluded().contains(context.key())) {
            return false;
        }
        if (s.included().contains(context.key())) {
            return true;
        }
        for (SegmentRule r : s.segment().rules()) {
            for (Clause c : r.clauses()) {
                if (c.op() == Model.Op.segmentMatch) {
                    throw new IllegalStateException("segment " + key + " refers to another segment");
                }
            }
            if (allMatch(r.clauses(), context)) {
                return true;
            }
        }
        return false;
    }

    private boolean compare(Model.Op op, Object actual, Object expected) {
        return switch (op) {
            case in -> equal(actual, expected);
            case startsWith -> strings(actual, expected) && ((String) actual).startsWith((String) expected);
            case endsWith -> strings(actual, expected) && ((String) actual).endsWith((String) expected);
            case contains -> strings(actual, expected) && ((String) actual).contains((String) expected);
            case matches ->
                strings(actual, expected)
                        && pattern((String) expected).matcher((String) actual).find();
            case lessThan -> numbers(actual, expected) && num(actual) < num(expected);
            case lessThanOrEqual -> numbers(actual, expected) && num(actual) <= num(expected);
            case greaterThan -> numbers(actual, expected) && num(actual) > num(expected);
            case greaterThanOrEqual -> numbers(actual, expected) && num(actual) >= num(expected);
            case semVerEqual -> semver(actual, expected) == 0;
            case semVerLessThan -> semver(actual, expected) == -1;
            case semVerGreaterThan -> semver(actual, expected) == 1;
            case segmentMatch -> throw new IllegalStateException("segmentMatch handled above");
        };
    }

    /** Strings, booleans and numbers (by value); anything else never matches, as in the JavaScript SDK. */
    private static boolean equal(Object a, Object b) {
        if (a instanceof Number x && b instanceof Number y) {
            return x.doubleValue() == y.doubleValue();
        }
        return (a instanceof String || a instanceof Boolean) && a.equals(b);
    }

    private static boolean strings(Object a, Object b) {
        return a instanceof String && b instanceof String;
    }

    private static boolean numbers(Object a, Object b) {
        return a instanceof Number && b instanceof Number;
    }

    private static double num(Object o) {
        return ((Number) o).doubleValue();
    }

    /** -1, 0 or 1; 2 when either side is not a version (so no semver operator matches). */
    private int semver(Object actual, Object expected) {
        SemVer x = SemVer.parse(actual);
        SemVer y = expected instanceof String text
                ? versions.computeIfAbsent(text, t -> Optional.ofNullable(SemVer.parse(t)))
                        .orElse(null)
                : null;
        return x == null || y == null ? 2 : Integer.signum(x.compareTo(y));
    }

    private Pattern pattern(String regex) {
        try {
            return patterns.computeIfAbsent(regex, Pattern::compile);
        } catch (PatternSyntaxException e) {
            throw new IllegalStateException("invalid regex " + regex);
        }
    }
}
