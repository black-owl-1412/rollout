package dev.rollout.server;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AdminApiTest extends ServerTest {

    static Map<String, Object> flag(String key, long version, int newWeight) {
        return Map.of(
                "key",
                key,
                "on",
                true,
                "variations",
                List.of(false, true),
                "offVariation",
                0,
                "fallthrough",
                Map.of(
                        "rollout",
                        List.of(
                                Map.of("variation", 1, "weight", newWeight),
                                Map.of("variation", 0, "weight", 10_000 - newWeight))),
                "version",
                version);
    }

    @Test
    void writesAreCompareAndSet() {
        Response created = admin("PUT", "/api/flags/cas", flag("cas", 0, 100));
        assertThat(created.status()).isEqualTo(200);
        assertThat(created.body().get("version").asLong()).isEqualTo(1);
        assertThat(created.body().get("salt").asText()).isEqualTo("cas");

        assertThat(admin("PUT", "/api/flags/cas", flag("cas", 1, 500))
                        .body()
                        .get("version")
                        .asLong())
                .isEqualTo(2);

        Response stale = admin("PUT", "/api/flags/cas", flag("cas", 1, 900));
        assertThat(stale.status()).isEqualTo(409);
        assertThat(stale.body().get("detail").asText())
                .isEqualTo("flag cas is at version 2, not 1: it changed since you read it; reload and retry");
        assertThat(admin("PUT", "/api/flags/cas", flag("cas", 0, 900)).status()).isEqualTo(409);
        assertThat(admin("GET", "/api/flags/cas", null)
                        .body()
                        .at("/fallthrough/rollout/0/weight")
                        .asInt())
                .isEqualTo(500);
    }

    @Test
    void deletedFlagsLeaveATombstoneSoVersionsNeverGoBack() {
        admin("PUT", "/api/flags/phoenix", flag("phoenix", 0, 100));
        assertThat(admin("DELETE", "/api/flags/phoenix?version=1", null).status())
                .isEqualTo(204);
        assertThat(admin("GET", "/api/flags/phoenix", null).status()).isEqualTo(404);
        assertThat(admin("DELETE", "/api/flags/phoenix?version=2", null).status())
                .isEqualTo(409);

        Response reborn = admin("PUT", "/api/flags/phoenix", flag("phoenix", 0, 100));
        assertThat(reborn.body().get("version").asLong()).isEqualTo(3);
    }

    @Test
    void invalidFlagsAreRefusedWithEveryProblem() {
        Map<String, Object> bad = new java.util.HashMap<>(flag("bad", 0, 100));
        bad.put("offVariation", 7);
        bad.put("fallthrough", Map.of("rollout", List.of(Map.of("variation", 1, "weight", 9000))));
        Response r = admin("PUT", "/api/flags/bad", bad);
        assertThat(r.status()).isEqualTo(422);
        assertThat(r.body().get("problems"))
                .extracting(JsonNode::asText)
                .containsExactlyInAnyOrder(
                        "offVariation: variation 7 does not exist (the flag has 2)",
                        "fallthrough: rollout weights add up to 9000, not 10,000 (100 %)");

        Response unknownOperator = admin(
                "PUT",
                "/api/flags/bad",
                Map.of(
                        "variations",
                        List.of(1, 2),
                        "rules",
                        List.of(Map.of("id", "r", "clauses", List.of(Map.of("attribute", "a", "op", "like"))))));
        assertThat(unknownOperator.status()).isEqualTo(400);
        assertThat(unknownOperator.body().get("detail").asText()).isEqualTo("invalid value at rules[0].clauses[0].op");

        assertThat(admin("PUT", "/api/flags/other", flag("bad", 0, 100)).status())
                .isEqualTo(400);
    }

    @Test
    void aSegmentInUseCannotBeDeleted() {
        assertThat(admin("PUT", "/api/segments/staff", Map.of("included", List.of("alice"), "version", 0))
                        .status())
                .isEqualTo(200);
        Map<String, Object> f = new java.util.HashMap<>(flag("staff-only", 0, 0));
        f.put(
                "rules",
                List.of(Map.of(
                        "id",
                        "staff",
                        "clauses",
                        List.of(Map.of("op", "segmentMatch", "values", List.of("staff"))),
                        "serve",
                        Map.of("variation", 1))));
        assertThat(admin("PUT", "/api/flags/staff-only", f).status()).isEqualTo(200);

        Response r = admin("DELETE", "/api/segments/staff?version=1", null);
        assertThat(r.status()).isEqualTo(409);
        assertThat(r.body().get("detail").asText()).isEqualTo("segment staff is used by staff-only");

        f.put("key", "uses-missing");
        f.put(
                "rules",
                List.of(Map.of(
                        "id", "x",
                        "clauses", List.of(Map.of("op", "segmentMatch", "values", List.of("nobody"))),
                        "serve", Map.of("variation", 1))));
        assertThat(admin("PUT", "/api/flags/uses-missing", f)
                        .body()
                        .get("problems")
                        .get(0)
                        .asText())
                .isEqualTo("rule 1: no segment called nobody");
    }

    @Test
    void everyChangeIsAuditedWithWhoAndWhat() {
        admin("PUT", "/api/flags/audited", flag("audited", 0, 100));
        admin("PUT", "/api/flags/audited", flag("audited", 1, 2500));
        JsonNode log = admin("GET", "/api/audit?kind=flag&key=audited", null).body();
        assertThat(log).hasSize(2);
        assertThat(log.get(0).get("action").asText()).isEqualTo("update");
        assertThat(log.get(0).get("actor").asText()).isEqualTo("alice");
        assertThat(log.get(0).at("/before/fallthrough/rollout/0/weight").asInt())
                .isEqualTo(100);
        assertThat(log.get(0).at("/after/fallthrough/rollout/0/weight").asInt()).isEqualTo(2500);
        assertThat(log.get(1).get("action").asText()).isEqualTo("create");
        assertThat(log.get(1).has("before")).isFalse();
    }

    @Test
    void eachCredentialOnlyOpensItsOwnDoor() {
        assertThat(call("GET", "/api/flags", null, null).status()).isEqualTo(401);
        assertThat(call("GET", "/api/flags", SDK, null).status()).isEqualTo(401);
        assertThat(call("GET", "/sdk/flags", ADMIN, null).status()).isEqualTo(401);
        assertThat(call("GET", "/sdk/flags", SDK, null).status()).isEqualTo(200);
        assertThat(call("GET", "/actuator/health", null, null).status()).isEqualTo(200);
    }
}
