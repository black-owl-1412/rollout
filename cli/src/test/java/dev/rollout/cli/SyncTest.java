package dev.rollout.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import dev.rollout.core.Model.Flag;
import dev.rollout.core.Model.Segment;
import dev.rollout.core.Model.Serve;
import dev.rollout.core.Model.WeightedVariation;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SyncTest {

    @TempDir
    Path dir;

    private static final String CHECKOUT = """
            segments:
              staff:
                included: [ann]
            flags:
              new-checkout:
                variations: [false, true]
                rules:
                  - id: staff
                    clauses: [{ op: segmentMatch, values: [staff] }]
                    serve: { variation: 1 }
            """;

    @Test
    void createsWhatIsMissingOffAndServingTheOffVariation() throws Exception {
        Sync.Plan plan = plan(CHECKOUT, List.of(), List.of(), false);
        assertThat(plan.problems()).isEmpty();
        assertThat(plan.changes())
                .extracting(Object::toString)
                .containsExactly("segment staff: create", "flag new-checkout: create");
        JsonNode flag = plan.changes().get(1).body();
        assertThat(flag.get("on").asBoolean()).isFalse();
        assertThat(flag.at("/fallthrough/variation").asInt()).isZero();
        assertThat(flag.get("salt").asText()).isEqualTo("new-checkout");
        assertThat(flag.get("version").asLong()).isZero();
    }

    /**
     * The kill switch was used in the dashboard and a guarded rollout moved the split. Neither field is in the file, so
     * a change to the rules leaves both alone.
     */
    @Test
    void updatesOnlyTheFieldsTheFilesWrite() throws Exception {
        Serve guardSplit = Serve.rollout(List.of(new WeightedVariation(0, 9_900), new WeightedVariation(1, 100)));
        Flag now = new Flag("new-checkout", null, false, List.of(false, true), 0, null, null, guardSplit, 7);
        Sync.Plan plan =
                plan(CHECKOUT, List.of(now), List.of(new Segment("staff", List.of("ann"), null, null, 2)), false);
        assertThat(plan.changes()).hasSize(1);
        Sync.Change update = plan.changes().getFirst();
        assertThat(update.toString()).isEqualTo("flag new-checkout: update");
        assertThat(update.fields()).containsOnlyKeys("rules");
        assertThat(update.version()).isEqualTo(7);
        assertThat(update.body().get("on").asBoolean()).isFalse();
        assertThat(update.body().at("/fallthrough/rollout/1/weight").asInt()).isEqualTo(100);
        assertThat(plan.unchangedSegments()).isEqualTo(1);
        assertThat(Sync.describe(plan))
                .containsExactly(
                        "flag new-checkout: update rules",
                        "    rules: [] -> [{\"id\":\"staff\",\"clauses\":[{\"attribute\":null,\"op\":\"segmentMatch\","
                                + "\"values\":[\"staff\"],\"negate\":false}],\"serve\":{\"variation\":1,\"rollout\":[],"
                                + "\"bucketBy\":\"key\"}}]");
    }

    @Test
    void deletesWhatTheFilesDoNotHaveOnlyWhenPruning() throws Exception {
        Flag other = new Flag("old-banner", null, true, List.of(true), 0, null, null, Serve.variation(0), 3);
        Segment unused = new Segment("former-staff", null, null, null, 4);
        assertThat(plan(CHECKOUT, List.of(other), List.of(unused), false).changes())
                .extracting(Object::toString)
                .containsExactly("segment staff: create", "flag new-checkout: create");
        assertThat(plan(CHECKOUT, List.of(other), List.of(unused), true).changes())
                .extracting(Object::toString)
                .containsExactly(
                        "segment staff: create",
                        "flag new-checkout: create",
                        "flag old-banner: delete",
                        "segment former-staff: delete");
    }

    @Test
    void nothingIsSentWhenAFlagWouldBeInvalid() throws Exception {
        Sync.Plan plan = plan("""
                flags:
                  split:
                    variations: [a, b]
                    fallthrough: { rollout: [{ variation: 0, weight: 5000 }, { variation: 1, weight: 4000 }] }
                  uses-a-pruned-segment:
                    variations: [false, true]
                    rules:
                      - id: r
                        clauses: [{ op: segmentMatch, values: [former-staff] }]
                        serve: { variation: 1 }
                """, List.of(), List.of(new Segment("former-staff", null, null, null, 1)), true);
        assertThat(plan.problems())
                .containsExactly(
                        "flag split: fallthrough: rollout weights add up to 9000, not 10,000 (100 %)",
                        "flag uses-a-pruned-segment: rule 1: no segment called former-staff");
    }

    private Sync.Plan plan(String yaml, List<Flag> flags, List<Segment> segments, boolean prune)
            throws IOException, FlagFiles.Invalid {
        Files.writeString(dir.resolve("flags.yaml"), yaml);
        return Sync.plan(FlagFiles.load(dir), flags, segments, prune);
    }
}
