package dev.rollout.server;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

class StreamTest extends ServerTest {

    private static final Duration WAIT = Duration.ofSeconds(10);

    @Autowired
    JdbcClient jdbc;

    @Test
    void anSdkGetsEveryFlagThenEveryChange() throws Exception {
        admin("PUT", "/api/flags/before-connect", AdminApiTest.flag("before-connect", 0, 100));
        try (SseClient sdk = new SseClient(http, uri("/sdk/stream"), SDK)) {
            JsonNode put = json.readTree(sdk.next("put", WAIT).data());
            assertThat(put.at("/flags/before-connect/version").asLong()).isEqualTo(1);

            admin("PUT", "/api/flags/live", AdminApiTest.flag("live", 0, 100));
            JsonNode patch = json.readTree(sdk.next("patch", WAIT).data());
            assertThat(patch.get("kind").asText()).isEqualTo("flag");
            assertThat(patch.at("/data/key").asText()).isEqualTo("live");
            assertThat(patch.at("/data/version").asLong()).isEqualTo(1);

            admin("DELETE", "/api/flags/live?version=1", null);
            JsonNode delete = json.readTree(sdk.next("delete", WAIT).data());
            assertThat(delete.get("key").asText()).isEqualTo("live");
            assertThat(delete.get("version").asLong()).isEqualTo(2);
        }
    }

    @Test
    void aRefusedChangeIsNeverStreamed() throws Exception {
        try (SseClient sdk = new SseClient(http, uri("/sdk/stream"), SDK)) {
            sdk.next("put", WAIT);
            var invalid = new java.util.HashMap<>(AdminApiTest.flag("never", 0, 100));
            invalid.put("offVariation", 9);
            assertThat(admin("PUT", "/api/flags/never", invalid).status()).isEqualTo(422);
            admin("PUT", "/api/flags/marker", AdminApiTest.flag("marker", 0, 100));
            // Notifications arrive in commit order, so if the refused change had leaked it would come first.
            assertThat(json.readTree(sdk.next("patch", WAIT).data())
                            .at("/data/key")
                            .asText())
                    .isEqualTo("marker");
        }
    }

    /**
     * Kills the server's LISTEN connection, as a database failover would. Changes made while it is down would be
     * lost, so after reconnecting the server sends every SDK a full copy.
     */
    @Test
    void afterLosingTheDatabaseConnectionSdksGetAFullCopy() throws Exception {
        try (SseClient sdk = new SseClient(http, uri("/sdk/stream"), SDK)) {
            sdk.next("put", WAIT);
            int killed = jdbc.sql(
                            "select count(pg_terminate_backend(pid)) from pg_stat_activity where query like 'LISTEN%'")
                    .query(Integer.class)
                    .single();
            assertThat(killed).isEqualTo(1);
            sdk.next("put", WAIT);

            admin("PUT", "/api/flags/after-failover", AdminApiTest.flag("after-failover", 0, 100));
            assertThat(json.readTree(sdk.next("patch", WAIT).data())
                            .at("/data/key")
                            .asText())
                    .isEqualTo("after-failover");
        }
    }
}
