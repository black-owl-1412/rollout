package dev.rollout.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.rollout.core.Context;
import dev.rollout.core.Evaluation;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RolloutClientTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Context ALICE = Context.of("alice");

    static String flag(String key, boolean on, long version) {
        return "{\"key\":\"" + key + "\",\"on\":" + on + ",\"variations\":[false,true],\"offVariation\":0,"
                + "\"fallthrough\":{\"variation\":1},\"version\":" + version + "}";
    }

    static String snapshot(String... flags) {
        StringBuilder s = new StringBuilder("{\"flags\":{");
        for (int i = 0; i < flags.length; i++) {
            String key = flags[i].replaceAll("^\\{\"key\":\"([^\"]+)\".*", "$1");
            s.append(i == 0 ? "" : ",").append('"').append(key).append("\":").append(flags[i]);
        }
        return s.append("},\"segments\":{}}").toString();
    }

    private static RolloutClient client(FakeServer server, Path cache) {
        return RolloutClient.builder(server.url(), FakeServer.KEY)
                .cacheFile(cache)
                .startWait(Duration.ofSeconds(5))
                .readTimeout(Duration.ofMillis(400))
                .build();
    }

    static void eventually(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) throw new AssertionError("condition not met within 10 s");
            Thread.sleep(10);
        }
    }

    @Test
    void appliesChangesInVersionOrderOnly() throws Exception {
        try (FakeServer server = new FakeServer()) {
            server.snapshot = snapshot(flag("checkout", true, 1));
            try (RolloutClient client = client(server, null)) {
                assertThat(client.status()).isEqualTo(RolloutClient.Status.LIVE);
                assertThat(client.boolValue("checkout", ALICE, false)).isTrue();

                server.send("patch", "{\"kind\":\"flag\",\"data\":" + flag("checkout", false, 2) + "}");
                eventually(() -> client.version("checkout") == 2);
                assertThat(client.boolValue("checkout", ALICE, true)).isFalse();

                // A late duplicate of an older version is ignored...
                server.send("patch", "{\"kind\":\"flag\",\"data\":" + flag("checkout", true, 1) + "}");
                server.send("delete", "{\"kind\":\"flag\",\"key\":\"checkout\",\"version\":3}");
                eventually(() -> client.version("checkout") == 0);
                // ...and so is one older than a delete.
                server.send("patch", "{\"kind\":\"flag\",\"data\":" + flag("checkout", true, 2) + "}");
                server.send("patch", "{\"kind\":\"flag\",\"data\":" + flag("marker", true, 1) + "}");
                eventually(() -> client.version("marker") == 1);
                Evaluation e = client.evaluate("checkout", ALICE, "default");
                assertThat(e.value()).isEqualTo("default");
                assertThat(e.error()).isEqualTo("flag not found: checkout");
            }
        }
    }

    @Test
    void keepsServingWhileDisconnectedAndResyncsOnReconnect() throws Exception {
        try (FakeServer server = new FakeServer()) {
            server.snapshot = snapshot(flag("checkout", true, 1));
            try (RolloutClient client = client(server, null)) {
                server.dropConnections();
                eventually(() -> client.status() == RolloutClient.Status.STALE || server.connects.get() > 1);
                assertThat(client.boolValue("checkout", ALICE, false)).isTrue();

                // A change made while it was away arrives in the full copy sent on reconnecting.
                server.snapshot = snapshot(flag("checkout", false, 2));
                eventually(() -> client.version("checkout") == 2);
                assertThat(client.status()).isEqualTo(RolloutClient.Status.LIVE);
                assertThat(client.boolValue("checkout", ALICE, true)).isFalse();
            }
        }
    }

    @Test
    void replacesAConnectionThatGoesSilent() throws Exception {
        try (FakeServer server = new FakeServer()) {
            server.snapshot = snapshot(flag("checkout", true, 1));
            try (RolloutClient client = client(server, null)) {
                server.responsive = false; // the next connections get nothing, like a half-open TCP connection
                server.snapshot = snapshot(flag("checkout", false, 2));
                int before = server.connects.get();
                eventually(() -> server.connects.get() >= before + 1);
                assertThat(client.boolValue("checkout", ALICE, false)).isTrue();
                server.responsive = true;
                eventually(() -> client.version("checkout") == 2);
            }
        }
    }

    @Test
    void startsFromTheCacheFileWhenTheServerIsDown(@TempDir Path dir) throws Exception {
        Path cache = dir.resolve("flags.json");
        String url;
        try (FakeServer server = new FakeServer()) {
            url = server.url();
            server.snapshot = snapshot(flag("checkout", true, 1));
            try (RolloutClient client = client(server, cache)) {
                server.send("patch", "{\"kind\":\"flag\",\"data\":" + flag("pricing", true, 4) + "}");
                eventually(() -> client.version("pricing") == 4);
            }
        }
        try (RolloutClient offline = RolloutClient.builder(url, FakeServer.KEY)
                .cacheFile(cache)
                .startWait(Duration.ofMillis(200))
                .build()) {
            assertThat(offline.status()).isEqualTo(RolloutClient.Status.STALE);
            assertThat(offline.boolValue("checkout", ALICE, false)).isTrue();
            assertThat(offline.version("pricing")).isEqualTo(4);
        }
    }

    @Test
    void withNoServerAndNoCacheEveryFlagGivesItsDefault() {
        try (RolloutClient client = RolloutClient.builder("http://127.0.0.1:9", FakeServer.KEY)
                .startWait(Duration.ofMillis(100))
                .build()) {
            assertThat(client.status()).isEqualTo(RolloutClient.Status.CONNECTING);
            assertThat(client.boolValue("checkout", ALICE, true)).isTrue();
            assertThat(client.evaluate("checkout", ALICE, 7).error()).isEqualTo("no flags received yet: checkout");
        }
    }

    @Test
    void aWrongKeyNeverConnects() throws Exception {
        try (FakeServer server = new FakeServer();
                RolloutClient client = RolloutClient.builder(server.url(), "wrong-key")
                        .startWait(Duration.ofMillis(300))
                        .build()) {
            assertThat(client.status()).isEqualTo(RolloutClient.Status.CONNECTING);
            assertThat(server.connects.get()).isPositive();
        }
    }

    /** The shared vectors, through the whole SDK: stream, JSON, copy, evaluation. */
    @Test
    void reproducesTheSharedVectors() throws Exception {
        JsonNode vectors = JSON.readTree(Path.of("..", "spec", "vectors.json").toFile());
        StringBuilder flags = new StringBuilder("{\"flags\":{");
        for (JsonNode f : vectors.get("flags")) {
            flags.append(flags.length() > 10 ? "," : "")
                    .append('"')
                    .append(f.get("key").asText())
                    .append("\":")
                    .append(f);
        }
        try (FakeServer server = new FakeServer()) {
            server.snapshot = flags.append("},\"segments\":{}}").toString();
            try (RolloutClient client = client(server, null)) {
                for (JsonNode v : vectors.get("evaluations")) {
                    JsonNode c = v.get("context");
                    @SuppressWarnings("unchecked")
                    Map<String, Object> attributes =
                            c.has("attributes") ? JSON.convertValue(c.get("attributes"), Map.class) : null;
                    Evaluation e = client.evaluate(
                            v.get("flag").asText(), new Context(c.get("key").asText(), attributes), null);
                    assertThat(e.reason().name())
                            .as(c.toString())
                            .isEqualTo(v.get("reason").asText());
                    if (!v.get("variation").isNull()) {
                        assertThat(e.variation())
                                .as(c.toString())
                                .isEqualTo(v.get("variation").asInt());
                    }
                }
            }
        }
    }

    @Test
    void exposuresCountUsersOncePerSplitAndTrackCreditsTheirVariation() throws Exception {
        String split = "{\"key\":\"checkout\",\"on\":true,\"variations\":[false,true],\"offVariation\":0,"
                + "\"targets\":[{\"variation\":1,\"keys\":[\"qa\"]}],"
                + "\"fallthrough\":{\"rollout\":[{\"variation\":0,\"weight\":5000},{\"variation\":1,\"weight\":5000}]},"
                + "\"version\":1}";
        try (FakeServer server = new FakeServer()) {
            server.snapshot = snapshot(split);
            RolloutClient client = RolloutClient.builder(server.url(), FakeServer.KEY)
                    .flushInterval(Duration.ofHours(1))
                    .build();
            for (int round = 0; round < 3; round++) {
                for (int u = 0; u < 100; u++) {
                    Evaluation e = client.evaluate("checkout", Context.of("user-" + u), false);
                    client.track(e, "error", u % 10 == 0 ? 1 : 0);
                }
            }
            client.track(client.evaluate("checkout", Context.of("qa"), false), "error", 1); // targeted: not counted

            server.eventsStatus = 503; // the first report fails and is kept for the next one
            client.flush();
            assertThat(server.reports).isEmpty();

            // A new split (version 2) counts its users afresh; a change elsewhere would not.
            server.send(
                    "patch",
                    "{\"kind\":\"flag\",\"data\":"
                            + split.replace("5000},{", "2000},{")
                                    .replace(":5000}", ":8000}")
                                    .replace("\"version\":1", "\"version\":2")
                            + "}");
            eventually(() -> client.version("checkout") == 2);
            for (int u = 0; u < 100; u++) client.evaluate("checkout", Context.of("user-" + u), false);

            server.eventsStatus = 202;
            client.close();
            JsonNode summaries = JSON.readTree(server.reports.get(0)).get("summaries");
            long exposuresV1 = 0, exposuresV2 = 0, errors = 0, errorSamples = 0;
            for (JsonNode s : summaries) {
                if (s.get("metric").asText().equals("$exposure")) {
                    if (s.get("version").asLong() == 1)
                        exposuresV1 += s.get("n").asLong();
                    else exposuresV2 += s.get("n").asLong();
                } else {
                    errorSamples += s.get("n").asLong();
                    errors += (long) s.get("sum").asDouble();
                }
            }
            assertThat(exposuresV1).isEqualTo(100);
            assertThat(exposuresV2).isEqualTo(100);
            assertThat(errorSamples).isEqualTo(300);
            assertThat(errors).isEqualTo(30);
        }
    }
}
