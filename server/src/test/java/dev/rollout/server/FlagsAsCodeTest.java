package dev.rollout.server;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.rollout.cli.AdminClient;
import dev.rollout.cli.FlagFiles;
import dev.rollout.cli.Sync;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The flags-as-code CLI against the real admin API. */
class FlagsAsCodeTest extends ServerTest {

    @TempDir
    Path dir;

    private AdminClient client() {
        return new AdminClient("http://localhost:" + port, ADMIN, "git 1a2b3c4");
    }

    private Sync.Plan plan() throws Exception {
        AdminClient client = client();
        return Sync.plan(FlagFiles.load(dir), client.flags(), client.segments(), false);
    }

    @Test
    void appliesTheFilesAsTheCommitAndLeavesTheKillSwitchToTheDashboard() throws Exception {
        Files.writeString(dir.resolve("flags.yaml"), """
                segments:
                  iac-staff:
                    included: [ann, bob]
                flags:
                  iac-checkout:
                    variations: [false, true]
                    rules:
                      - id: staff
                        clauses: [{ op: segmentMatch, values: [iac-staff] }]
                        serve: { variation: 1 }
                """);
        Sync.Plan plan = plan();
        assertThat(plan.changes())
                .extracting(Object::toString)
                .containsExactly("segment iac-staff: create", "flag iac-checkout: create");
        List<String> out = new ArrayList<>();
        assertThat(Sync.apply(plan, client(), out::add)).isEqualTo(2);
        assertThat(out)
                .containsExactly(
                        "segment iac-staff: created, now version 1", "flag iac-checkout: created, now version 1");

        JsonNode log =
                admin("GET", "/api/audit?kind=flag&key=iac-checkout", null).body();
        assertThat(log.get(0).get("actor").asText()).isEqualTo("git 1a2b3c4");

        // Someone turns the flag on in the dashboard. The files do not mention "on", so the next sync keeps it on.
        ObjectNode flag =
                (ObjectNode) admin("GET", "/api/flags/iac-checkout", null).body();
        assertThat(admin("PUT", "/api/flags/iac-checkout", flag.put("on", true)).status())
                .isEqualTo(200);
        assertThat(plan().changes()).isEmpty();
    }

    @Test
    void stopsIfTheServerChangedAfterThePlan() throws Exception {
        Files.writeString(dir.resolve("flags.yaml"), """
                flags:
                  iac-banner:
                    variations: [off, spring, summer]
                """);
        Sync.apply(plan(), client(), line -> {});
        Files.writeString(dir.resolve("flags.yaml"), """
                flags:
                  iac-banner:
                    variations: [off, spring, summer]
                    offVariation: 0
                    fallthrough: { variation: 2 }
                """);
        Sync.Plan plan = plan();
        assertThat(Sync.describe(plan))
                .containsExactly(
                        "flag iac-banner: update fallthrough",
                        "    fallthrough: {\"variation\":0,\"rollout\":[],\"bucketBy\":\"key\"} -> {\"variation\":2,"
                                + "\"rollout\":[],\"bucketBy\":\"key\"}");

        ObjectNode flag =
                (ObjectNode) admin("GET", "/api/flags/iac-banner", null).body();
        admin("PUT", "/api/flags/iac-banner", flag.put("on", true));

        List<String> out = new ArrayList<>();
        assertThat(Sync.apply(plan, client(), out::add)).isZero();
        assertThat(out)
                .containsExactly("flag iac-banner: update refused: flag iac-banner is at version 2, not 1: it changed"
                        + " since you read it; reload and retry");
    }
}
