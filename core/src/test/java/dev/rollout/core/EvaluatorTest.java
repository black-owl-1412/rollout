package dev.rollout.core;

import static org.assertj.core.api.Assertions.assertThat;

import dev.rollout.core.Evaluation.Reason;
import dev.rollout.core.Model.Clause;
import dev.rollout.core.Model.Flag;
import dev.rollout.core.Model.Op;
import dev.rollout.core.Model.Rule;
import dev.rollout.core.Model.Segment;
import dev.rollout.core.Model.SegmentRule;
import dev.rollout.core.Model.Serve;
import dev.rollout.core.Model.Target;
import dev.rollout.core.Model.WeightedVariation;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EvaluatorTest {

    private final Evaluator evaluator = new Evaluator(Map.of(
            "beta-testers",
            new Segment(
                    "beta-testers",
                    List.of("alice"),
                    List.of("mallory"),
                    List.of(new SegmentRule(
                            List.of(new Clause("email", Op.endsWith, List.of("@rollout.dev"), false)))))));

    private static Flag flag(boolean on, List<Target> targets, List<Rule> rules, Serve fallthrough) {
        return new Flag("checkout", "s", on, List.of("old", "new"), 0, targets, rules, fallthrough, 1);
    }

    private static Rule rule(String id, Clause clause, int variation) {
        return new Rule(id, List.of(clause), Serve.variation(variation));
    }

    private static Serve percent(int newPercentBps) {
        return Serve.rollout(List.of(
                new WeightedVariation(1, newPercentBps), new WeightedVariation(0, Bucketing.BUCKETS - newPercentBps)));
    }

    private Evaluation eval(Flag f, Context c) {
        return evaluator.evaluate(f, c, "default");
    }

    @Test
    void offServesTheOffVariationWhateverTheRules() {
        Flag f = flag(false, List.of(new Target(1, List.of("bob"))), List.of(), Serve.variation(1));
        Evaluation e = eval(f, Context.of("bob"));
        assertThat(e.value()).isEqualTo("old");
        assertThat(e.reason()).isEqualTo(Reason.OFF);
    }

    @Test
    void targetsComeBeforeRulesAndRulesBeforeFallthrough() {
        Flag f = flag(
                true,
                List.of(new Target(0, List.of("bob"))),
                List.of(rule("vip", new Clause("plan", Op.in, List.of("vip"), false), 1)),
                Serve.variation(0));
        assertThat(eval(f, new Context("bob", Map.of("plan", "vip"))).reason()).isEqualTo(Reason.TARGET);
        Evaluation ruled = eval(f, new Context("carol", Map.of("plan", "vip")));
        assertThat(ruled.reason()).isEqualTo(Reason.RULE_MATCH);
        assertThat(ruled.ruleId()).isEqualTo("vip");
        assertThat(ruled.value()).isEqualTo("new");
        assertThat(eval(f, Context.of("dave")).reason()).isEqualTo(Reason.FALLTHROUGH);
    }

    @Test
    void operators() {
        Context c = new Context(
                "u1", Map.of("email", "ana@bank.com", "age", 30, "app", "2.4.1", "groups", List.of("ops", "beta")));
        assertThat(match(new Clause("email", Op.endsWith, List.of("@bank.com"), false), c))
                .isTrue();
        assertThat(match(new Clause("email", Op.startsWith, List.of("bob", "ana"), false), c))
                .isTrue();
        assertThat(match(new Clause("email", Op.matches, List.of("^[a-z]+@"), false), c))
                .isTrue();
        assertThat(match(new Clause("age", Op.greaterThanOrEqual, List.of(30), false), c))
                .isTrue();
        assertThat(match(new Clause("age", Op.lessThan, List.of(30.0), false), c))
                .isFalse();
        assertThat(match(new Clause("age", Op.in, List.of(30.0), false), c)).isTrue();
        assertThat(match(new Clause("app", Op.semVerLessThan, List.of("2.10.0"), false), c))
                .isTrue(); // 2.4.1 < 2.10.0 as versions, though not as strings
        assertThat(match(new Clause("app", Op.semVerGreaterThan, List.of("2.4.1-rc.1"), false), c))
                .isTrue();
        assertThat(match(new Clause("groups", Op.in, List.of("beta"), false), c))
                .isTrue();
        assertThat(match(new Clause("email", Op.in, List.of("x@y.z"), true), c)).isTrue();
        // A missing attribute never matches, even negated: "not in [x]" must not catch users we know nothing about.
        assertThat(match(new Clause("country", Op.in, List.of("FR"), true), c)).isFalse();
        // Type mismatches don't match rather than fail.
        assertThat(match(new Clause("age", Op.startsWith, List.of("3"), false), c))
                .isFalse();
    }

    private boolean match(Clause clause, Context c) {
        return evaluator.matches(clause, c);
    }

    @Test
    void segments() {
        Clause inBeta = new Clause(null, Op.segmentMatch, List.of("beta-testers"), false);
        Flag f = flag(true, List.of(), List.of(rule("beta", inBeta, 1)), Serve.variation(0));
        assertThat(eval(f, Context.of("alice")).value()).isEqualTo("new"); // included
        assertThat(eval(f, new Context("eve", Map.of("email", "eve@rollout.dev")))
                        .value())
                .isEqualTo("new"); // by rule
        assertThat(eval(f, new Context("mallory", Map.of("email", "mallory@rollout.dev")))
                        .value())
                .isEqualTo("old"); // excluded wins over the rule
    }

    @Test
    void badDataGivesTheDefaultInsteadOfThrowing() {
        Flag badIndex = flag(true, List.of(), List.of(), Serve.variation(7));
        assertThat(eval(badIndex, Context.of("u")).value()).isEqualTo("default");
        assertThat(eval(badIndex, Context.of("u")).reason()).isEqualTo(Reason.ERROR);

        Flag badWeights = flag(true, List.of(), List.of(), Serve.rollout(List.of(new WeightedVariation(1, 10))));
        assertThat(eval(badWeights, Context.of("u")).error()).contains("10,000");

        Flag badRegex =
                flag(true, List.of(), List.of(rule("r", new Clause("key", Op.matches, List.of("("), false), 1)), null);
        assertThat(eval(badRegex, Context.of("u")).reason()).isEqualTo(Reason.ERROR);

        Flag unknownSegment = flag(
                true,
                List.of(),
                List.of(rule("r", new Clause(null, Op.segmentMatch, List.of("nope"), false), 1)),
                Serve.variation(0));
        assertThat(eval(unknownSegment, Context.of("u")).error()).contains("unknown segment");

        assertThat(evaluator.evaluate(null, Context.of("u"), false).value()).isEqualTo(false);
    }

    @Test
    void rolloutIsStableAndOnlyAddsUsersWhenIncreased() {
        int users = 20_000;
        int at10 = 0;
        int at25 = 0;
        for (int i = 0; i < users; i++) {
            Context c = Context.of("user-" + i);
            boolean in10 = "new"
                    .equals(eval(flag(true, List.of(), List.of(), percent(1000)), c)
                            .value());
            boolean in25 = "new"
                    .equals(eval(flag(true, List.of(), List.of(), percent(2500)), c)
                            .value());
            assertThat(eval(flag(true, List.of(), List.of(), percent(1000)), c).value())
                    .isEqualTo(in10 ? "new" : "old"); // the same answer every time
            if (in10) {
                assertThat(in25).as("user-%d left the rollout when it grew", i).isTrue();
            }
            at10 += in10 ? 1 : 0;
            at25 += in25 ? 1 : 0;
        }
        // 10 % and 25 % of 20,000 users, within about 4 standard deviations.
        assertThat(at10).isBetween(2000 - 170, 2000 + 170);
        assertThat(at25).isBetween(5000 - 250, 5000 + 250);
    }

    @Test
    void bucketsAreUniform() {
        int[] counts = new int[10];
        int n = 100_000;
        for (int i = 0; i < n; i++) {
            counts[Bucketing.bucket("f", "s", "user-" + i) / 1000]++;
        }
        double chi2 = 0;
        for (int c : counts) {
            chi2 += Math.pow(c - n / 10.0, 2) / (n / 10.0);
        }
        // 9 degrees of freedom: 27.88 is the 0.1 % critical value.
        assertThat(chi2).isLessThan(27.88);
    }

    @Test
    void saltsMakeRolloutsIndependent() {
        int both = 0;
        int n = 20_000;
        for (int i = 0; i < n; i++) {
            boolean a = Bucketing.bucket("flag-a", "flag-a", "u" + i) < 5000;
            boolean b = Bucketing.bucket("flag-b", "flag-b", "u" + i) < 5000;
            both += a && b ? 1 : 0;
        }
        assertThat(both).isBetween(5000 - 250, 5000 + 250); // 50 % × 50 % if independent
    }
}
