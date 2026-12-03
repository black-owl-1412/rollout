package dev.rollout.core;

import static org.assertj.core.api.Assertions.assertThat;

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
import java.util.Set;
import org.junit.jupiter.api.Test;

class ValidatorTest {

    private static Flag flag(String key, List<Target> targets, List<Rule> rules, Serve fallthrough) {
        return new Flag(key, null, true, List.of(false, true), 0, targets, rules, fallthrough, 0);
    }

    @Test
    void aSimpleFlagIsValid() {
        Flag f = flag(
                "new-checkout",
                List.of(new Target(1, List.of("qa-1"))),
                List.of(new Rule("vip", List.of(new Clause("plan", Op.in, List.of("vip"), false)), Serve.variation(1))),
                Serve.rollout(List.of(new WeightedVariation(1, 500), new WeightedVariation(0, 9500))));
        assertThat(Validator.flag(f, Set.of())).isEmpty();
    }

    @Test
    void reportsEveryProblem() {
        Flag f = new Flag(
                "Bad Key",
                null,
                true,
                List.of("a", "b"),
                5,
                List.of(new Target(0, List.of("u1")), new Target(1, List.of("u1"))),
                List.of(
                        new Rule(
                                "r",
                                List.of(new Clause("age", Op.greaterThan, List.of("18"), false)),
                                Serve.variation(0)),
                        new Rule(
                                "r", List.of(new Clause("email", Op.matches, List.of("("), false)), Serve.variation(0)),
                        new Rule("s", List.of(new Clause(null, Op.segmentMatch, List.of("nope"), false)), null),
                        new Rule(
                                "v",
                                List.of(new Clause("app", Op.semVerLessThan, List.of("two"), false)),
                                Serve.variation(1))),
                Serve.rollout(List.of(new WeightedVariation(0, 5000), new WeightedVariation(1, 4000))),
                0);
        assertThat(Validator.flag(f, Set.of()))
                .containsExactlyInAnyOrder(
                        "key must be 1-100 characters: lower-case letters, digits, '.', '_' or '-'",
                        "offVariation: variation 5 does not exist (the flag has 2)",
                        "context u1 is targeted twice",
                        "rule 1: greaterThan compares numbers, not 18",
                        "rule 2: rule id r is used twice",
                        "rule 2: invalid regular expression (",
                        "rule 3: no segment called nope",
                        "rule 3: nothing to serve",
                        "rule 4: two is not a version like 2.4.0",
                        "fallthrough: rollout weights add up to 9000, not 10,000 (100 %)");
    }

    @Test
    void servesExactlyOneThing() {
        Serve both = new Serve(1, List.of(new WeightedVariation(1, 10_000)), null);
        assertThat(Validator.flag(flag("f", List.of(), List.of(), both), Set.of()))
                .containsExactly("fallthrough: serve either one variation or a percentage rollout");
    }

    @Test
    void segmentsCannotNest() {
        Segment s = new Segment(
                "beta",
                List.of(),
                List.of(),
                List.of(new SegmentRule(List.of(new Clause(null, Op.segmentMatch, List.of("other"), false)))),
                1);
        assertThat(Validator.segment(s)).containsExactly("segment rule 1: a segment cannot refer to another segment");
    }
}
