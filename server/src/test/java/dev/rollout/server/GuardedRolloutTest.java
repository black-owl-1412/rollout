package dev.rollout.server;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import dev.rollout.core.Context;
import dev.rollout.core.Evaluation;
import dev.rollout.sdk.RolloutClient;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Guarded rollouts end to end: the real SDK evaluates the flag and reports errors, the server's controller reads
 * them and moves the flag, and the SDK receives each move over the stream.
 */
class GuardedRolloutTest extends ServerTest {

    private static Map<String, Object> plan(double alpha) {
        return Map.of(
                "from",
                0,
                "to",
                1,
                "stages",
                List.of(
                        Map.of("weight", 100, "minSamples", 300),
                        Map.of("weight", 1000, "minSamples", 600),
                        Map.of("weight", 5000, "minSamples", 1000)),
                "guards",
                List.of(Map.of("metric", "error", "higherIsWorse", true, "tolerance", 0)),
                "alpha",
                alpha);
    }

    private void createFlag(String key) {
        Map<String, Object> flag = new HashMap<>(AdminApiTest.flag(key, 0, 0));
        flag.put("fallthrough", Map.of("variation", 0));
        assertThat(admin("PUT", "/api/flags/" + key, flag).status()).isEqualTo(200);
    }

    private record Outcome(String status, Set<String> exposed, long requests) {}

    /**
     * Requests from 50,000 users at about 20 per millisecond. Each request evaluates the flag, fails with the
     * variation's error rate, and reports the result, until the rollout ends.
     */
    private Outcome traffic(String key, double oldErrorRate, double newErrorRate) throws Exception {
        Random random = new Random(1);
        Set<String> exposed = new HashSet<>();
        long requests = 0;
        try (RolloutClient client = RolloutClient.builder("http://localhost:" + port, SDK)
                .flushInterval(Duration.ofMillis(100))
                .build()) {
            long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
            while (System.nanoTime() < deadline) {
                for (int i = 0; i < 20; i++, requests++) {
                    String user = "user-" + random.nextInt(50_000);
                    Evaluation e = client.evaluate(key, Context.of(user), false);
                    boolean newVersion = Boolean.TRUE.equals(e.value());
                    if (newVersion) exposed.add(user);
                    client.track(e, "error", random.nextDouble() < (newVersion ? newErrorRate : oldErrorRate) ? 1 : 0);
                }
                Thread.sleep(1);
                if (requests % 2_000 == 0) {
                    String status = admin("GET", "/api/flags/" + key + "/rollout", null)
                            .body()
                            .get("status")
                            .asText();
                    if (!status.equals("RUNNING")) return new Outcome(status, exposed, requests);
                }
            }
        }
        throw new AssertionError("the rollout did not finish within 60 s");
    }

    @Test
    void aBadReleaseIsRolledBackWithoutAnyoneWatching() throws Exception {
        createFlag("pay-v2");
        assertThat(admin("POST", "/api/flags/pay-v2/rollout", plan(0.05)).status())
                .isEqualTo(201);

        Outcome o = traffic("pay-v2", 0.01, 0.20);

        assertThat(o.status()).isEqualTo("ROLLED_BACK");
        JsonNode rollout = admin("GET", "/api/flags/pay-v2/rollout", null).body();
        assertThat(rollout.get("lastDecision").asText()).startsWith("rolled back at stage 1: error is worse");
        assertThat(rollout.at("/evidence/error/lower").asDouble()).isPositive();
        assertThat(admin("GET", "/api/flags/pay-v2", null)
                        .body()
                        .at("/fallthrough/variation")
                        .asInt())
                .isZero();
        JsonNode audit = admin("GET", "/api/audit?kind=flag&key=pay-v2&limit=1", null)
                .body()
                .get(0);
        assertThat(audit.get("actor").asText()).isEqualTo("guard");
        assertThat(audit.get("note").asText()).startsWith("rolled back");
        // Stopped at the 1 % stage: a few hundred of the 50,000 users ever saw the bad version.
        assertThat(o.exposed().size()).isLessThan(1_000);
    }

    @Test
    void aGoodReleaseGoesThroughEveryStage() throws Exception {
        createFlag("search-v2");
        // A smaller alpha keeps this test from failing in the 1 run in 20 where a sound release looks worse by chance.
        assertThat(admin("POST", "/api/flags/search-v2/rollout", plan(0.001)).status())
                .isEqualTo(201);

        Outcome o = traffic("search-v2", 0.01, 0.01);

        assertThat(o.status()).isEqualTo("COMPLETED");
        assertThat(admin("GET", "/api/flags/search-v2", null)
                        .body()
                        .at("/fallthrough/variation")
                        .asInt())
                .isEqualTo(1);
        List<String> moves = admin("GET", "/api/audit?kind=flag&key=search-v2", null).body().findValues("note").stream()
                .map(JsonNode::asText)
                .toList();
        assertThat(moves.get(0)).startsWith("all 3 stages passed");
        assertThat(moves.get(1)).startsWith("stage 2 passed; stage 3: 50 %");
        assertThat(moves.get(2)).startsWith("stage 1 passed; stage 2: 10 %");
        assertThat(moves.get(3)).startsWith("guarded rollout started");
    }

    @Test
    void whileARolloutRunsOnlyItMovesTheSplit() {
        createFlag("locked");
        admin("POST", "/api/flags/locked/rollout", plan(0.05));
        JsonNode flag = admin("GET", "/api/flags/locked", null).body();

        Map<String, Object> edit = json.convertValue(flag, Map.class);
        edit.put("fallthrough", Map.of("variation", 1));
        Response r = admin("PUT", "/api/flags/locked", edit);
        assertThat(r.status()).isEqualTo(409);
        assertThat(r.body().get("detail").asText()).contains("abort it before changing them");

        edit.put("fallthrough", json.convertValue(flag.get("fallthrough"), Map.class));
        edit.put("targets", List.of(Map.of("variation", 1, "keys", List.of("qa-team"))));
        assertThat(admin("PUT", "/api/flags/locked", edit).status()).isEqualTo(200);
        assertThat(admin("DELETE", "/api/flags/locked?version=3", null).status())
                .isEqualTo(409);
        assertThat(admin("POST", "/api/flags/locked/rollout", plan(0.05)).status())
                .isEqualTo(409);

        JsonNode aborted =
                admin("POST", "/api/flags/locked/rollout/abort", null).body();
        assertThat(aborted.get("status").asText()).isEqualTo("ABORTED");
        assertThat(aborted.get("lastDecision").asText()).startsWith("aborted by alice at stage 1");
        assertThat(admin("GET", "/api/flags/locked", null)
                        .body()
                        .at("/fallthrough/variation")
                        .asInt())
                .isZero();
    }

    @Test
    void aRolloutNeedsASensiblePlanAndALiveFlag() {
        createFlag("plans");
        Map<String, Object> backwards = new HashMap<>(plan(0.05));
        backwards.put(
                "stages", List.of(Map.of("weight", 500, "minSamples", 10), Map.of("weight", 100, "minSamples", 10)));
        Response r = admin("POST", "/api/flags/plans/rollout", backwards);
        assertThat(r.status()).isEqualTo(400);
        assertThat(r.body().get("detail").asText()).contains("stages must increase");

        Map<String, Object> noSuchVariation = new HashMap<>(plan(0.05));
        noSuchVariation.put("to", 4);
        assertThat(admin("POST", "/api/flags/plans/rollout", noSuchVariation).status())
                .isEqualTo(422);
        assertThat(admin("POST", "/api/flags/nope/rollout", plan(0.05)).status())
                .isEqualTo(404);
    }

    @Test
    void experimentResultsAndTheSampleRatioCheck() {
        Map<String, Object> flag = new HashMap<>(AdminApiTest.flag("pricing", 0, 5000));
        assertThat(admin("PUT", "/api/flags/pricing", flag).status()).isEqualTo(200);
        report(List.of(
                summary("pricing", 0, "$exposure", 1000, 1000, 1000),
                summary("pricing", 1, "$exposure", 1000, 1000, 1000),
                summary("pricing", 0, "conversion", 1000, 100, 100),
                summary("pricing", 1, "conversion", 1000, 160, 160),
                summary("no-such-flag", 0, "conversion", 1000, 100, 100)));

        JsonNode results = admin("GET", "/api/flags/pricing/results", null).body();
        assertThat(results.get("control").asInt()).isZero();
        assertThat(results.at("/srm/mismatch").asBoolean()).isFalse();
        JsonNode versus = results.at("/metrics/conversion/versusControl/0");
        assertThat(versus.get("difference").asDouble()).isCloseTo(0.06, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(versus.get("lower").asDouble()).isPositive();
        assertThat(results.at("/metrics/conversion/variations/1/mean").asDouble())
                .isEqualTo(0.16);

        report(List.of(summary("pricing", 1, "$exposure", 250, 250, 250)));
        JsonNode skewed = admin("GET", "/api/flags/pricing/results", null).body();
        assertThat(skewed.at("/srm/users/1").asLong()).isEqualTo(1250);
        assertThat(skewed.at("/srm/mismatch").asBoolean()).isTrue();
    }

    private static Map<String, Object> summary(
            String flag, int variation, String metric, long n, double sum, double sumSq) {
        return Map.of(
                "flag",
                flag,
                "version",
                1,
                "variation",
                variation,
                "metric",
                metric,
                "n",
                n,
                "sum",
                sum,
                "sumSq",
                sumSq);
    }

    private void report(List<Map<String, Object>> summaries) {
        assertThat(call("POST", "/sdk/events", SDK, Map.of("summaries", summaries))
                        .status())
                .isEqualTo(202);
    }
}
