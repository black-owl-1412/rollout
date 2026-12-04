package dev.rollout.cli;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.rollout.core.Model.Flag;
import dev.rollout.core.Model.Segment;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

/** The admin API, as the sync uses it. Every write carries the actor, which the audit log records. */
public final class AdminClient {

    /** The server refused a request (a 4xx answer): its reason, and each validation problem it listed. */
    public static final class Refused extends Exception {
        Refused(String message) {
            super(message);
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final String server;
    private final String token;
    private final String actor;

    public AdminClient(String server, String token, String actor) {
        this.server = server.replaceAll("/+$", "");
        this.token = token;
        this.actor = actor;
    }

    public List<Flag> flags() throws IOException, Refused {
        return JSON.convertValue(send("GET", "/api/flags", null), new TypeReference<>() {});
    }

    public List<Segment> segments() throws IOException, Refused {
        return JSON.convertValue(send("GET", "/api/segments", null), new TypeReference<>() {});
    }

    /** Creates (body version 0) or replaces (body version = the current one) a flag or segment. */
    public JsonNode put(String kind, String key, JsonNode body) throws Refused {
        return unchecked(() -> send("PUT", path(kind, key), body));
    }

    public void delete(String kind, String key, long version) throws Refused {
        unchecked(() -> send("DELETE", path(kind, key) + "?version=" + version, null));
    }

    private static String path(String kind, String key) {
        return "/api/" + kind + "s/" + URLEncoder.encode(key, StandardCharsets.UTF_8);
    }

    private interface Call {
        JsonNode run() throws IOException, Refused;
    }

    /** A write that fails on the network is reported like a refusal: apply stops either way. */
    private static JsonNode unchecked(Call call) throws Refused {
        try {
            return call.run();
        } catch (IOException e) {
            throw new Refused("no answer from the server: " + e.getMessage());
        }
    }

    private JsonNode send(String method, String path, JsonNode body) throws IOException, Refused {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(server + path))
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + token)
                .header("X-Actor", actor)
                .header("Content-Type", "application/json")
                .method(
                        method,
                        body == null
                                ? HttpRequest.BodyPublishers.noBody()
                                : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        HttpResponse<String> response;
        try {
            response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
        int status = response.statusCode();
        if (status / 100 == 2) {
            return response.body().isEmpty() ? null : JSON.readTree(response.body());
        }
        if (status / 100 == 4) throw new Refused(reason(response.body(), status));
        throw new IOException(method + " " + path + ": HTTP " + status);
    }

    /** The problem detail's message, followed by its list of problems if it has one. */
    private static String reason(String body, int status) {
        try {
            JsonNode problem = JSON.readTree(body);
            StringBuilder s = new StringBuilder(problem.path("detail").asText("HTTP " + status));
            for (JsonNode p : problem.path("problems")) s.append("\n    ").append(p.asText());
            return s.toString();
        } catch (IOException e) {
            return "HTTP " + status;
        }
    }
}
