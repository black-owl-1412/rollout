package dev.rollout.core;

import dev.rollout.core.Model.Clause;
import dev.rollout.core.Model.Flag;
import dev.rollout.core.Model.Op;
import dev.rollout.core.Model.Rule;
import dev.rollout.core.Model.Segment;
import dev.rollout.core.Model.Serve;
import dev.rollout.core.Model.Target;
import dev.rollout.core.Model.WeightedVariation;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Checks flags and segments before they are stored, so the evaluator's error path is for corrupted data only. Returns
 * every problem found, in plain words, rather than stopping at the first.
 */
public final class Validator {

    public static final Pattern KEY = Pattern.compile("^[a-z0-9][a-z0-9._-]{0,99}$");
    private static final Set<Op> NUMERIC =
            EnumSet.of(Op.lessThan, Op.lessThanOrEqual, Op.greaterThan, Op.greaterThanOrEqual);
    private static final Set<Op> SEMVER = EnumSet.of(Op.semVerEqual, Op.semVerLessThan, Op.semVerGreaterThan);
    private static final Set<Op> STRING = EnumSet.of(Op.startsWith, Op.endsWith, Op.contains, Op.matches);

    private Validator() {}

    public static List<String> flag(Flag f, Set<String> segmentKeys) {
        List<String> problems = new ArrayList<>();
        if (f.key() == null || !KEY.matcher(f.key()).matches()) {
            problems.add("key must be 1-100 characters: lower-case letters, digits, '.', '_' or '-'");
        }
        int n = f.variations().size();
        if (n == 0) {
            problems.add("a flag needs at least one variation");
        }
        variation(problems, "offVariation", f.offVariation(), n);
        Set<String> targeted = new HashSet<>();
        for (Target t : f.targets()) {
            variation(problems, "target", t.variation(), n);
            for (String key : t.keys()) {
                if (!targeted.add(key)) problems.add("context " + key + " is targeted twice");
            }
        }
        Set<String> ruleIds = new HashSet<>();
        for (int i = 0; i < f.rules().size(); i++) {
            Rule r = f.rules().get(i);
            String where = "rule " + (i + 1);
            if (r.id() == null || r.id().isBlank()) problems.add(where + " needs an id");
            else if (!ruleIds.add(r.id())) problems.add(where + ": rule id " + r.id() + " is used twice");
            if (r.clauses().isEmpty()) problems.add(where + " has no conditions");
            for (Clause c : r.clauses()) clause(problems, where, c, segmentKeys, true);
            serve(problems, where, r.serve(), n);
        }
        serve(problems, "fallthrough", f.fallthrough(), n);
        return problems;
    }

    public static List<String> segment(Segment s) {
        List<String> problems = new ArrayList<>();
        if (s.key() == null || !KEY.matcher(s.key()).matches()) {
            problems.add("key must be 1-100 characters: lower-case letters, digits, '.', '_' or '-'");
        }
        for (int i = 0; i < s.rules().size(); i++) {
            String where = "segment rule " + (i + 1);
            if (s.rules().get(i).clauses().isEmpty()) problems.add(where + " has no conditions");
            for (Clause c : s.rules().get(i).clauses()) clause(problems, where, c, Set.of(), false);
        }
        return problems;
    }

    private static void variation(List<String> problems, String where, Integer index, int n) {
        if (index == null || index < 0 || index >= n) {
            problems.add(where + ": variation " + index + " does not exist (the flag has " + n + ")");
        }
    }

    private static void serve(List<String> problems, String where, Serve s, int n) {
        if (s == null) {
            problems.add(where + ": nothing to serve");
            return;
        }
        boolean single = s.variation() != null;
        boolean split = !s.rollout().isEmpty();
        if (single == split) {
            problems.add(where + ": serve either one variation or a percentage rollout");
            return;
        }
        if (single) {
            variation(problems, where, s.variation(), n);
            return;
        }
        int total = 0;
        Set<Integer> seen = new HashSet<>();
        for (WeightedVariation wv : s.rollout()) {
            variation(problems, where, wv.variation(), n);
            if (wv.weight() < 0) problems.add(where + ": negative weight");
            if (!seen.add(wv.variation())) problems.add(where + ": variation " + wv.variation() + " appears twice");
            total += wv.weight();
        }
        if (total != Bucketing.BUCKETS) {
            problems.add(where + ": rollout weights add up to " + total + ", not 10,000 (100 %)");
        }
    }

    private static void clause(
            List<String> problems, String where, Clause c, Set<String> segmentKeys, boolean segmentsAllowed) {
        if (c.op() == null) {
            problems.add(where + ": unknown operator");
            return;
        }
        if (c.values().isEmpty()) problems.add(where + ": " + c.op() + " needs at least one value");
        if (c.op() == Op.segmentMatch) {
            if (!segmentsAllowed) {
                problems.add(where + ": a segment cannot refer to another segment");
                return;
            }
            for (Object v : c.values()) {
                if (!segmentKeys.contains(String.valueOf(v))) problems.add(where + ": no segment called " + v);
            }
            return;
        }
        if (c.attribute() == null || c.attribute().isBlank())
            problems.add(where + ": " + c.op() + " needs an attribute");
        for (Object v : c.values()) {
            if (NUMERIC.contains(c.op()) && !(v instanceof Number)) {
                problems.add(where + ": " + c.op() + " compares numbers, not " + v);
            } else if (SEMVER.contains(c.op()) && SemVer.parse(v) == null) {
                problems.add(where + ": " + v + " is not a version like 2.4.0");
            } else if (STRING.contains(c.op()) && !(v instanceof String)) {
                problems.add(where + ": " + c.op() + " compares text, not " + v);
            } else if (c.op() == Op.matches) {
                try {
                    Pattern.compile((String) v);
                } catch (PatternSyntaxException e) {
                    problems.add(where + ": invalid regular expression " + v);
                }
            }
        }
    }
}
