package dev.rollout.bench;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.rollout.sdk.RolloutClient;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;
import java.util.concurrent.locks.LockSupport;

/**
 * How long a change takes to reach every connected SDK. Starts N Java SDK clients against a running server, then
 * changes a flag through the admin API M times; for each change and each client, the time from just before the
 * request is sent until the client has the new version. The clients are polled every 50 µs or so.
 *
 * <pre>
 * java -cp bench/target/benchmarks.jar dev.rollout.bench.PropagationLatency \
 *     http://localhost:8080 ADMIN_TOKEN SDK_KEY [clients=50] [changes=200]
 * </pre>
 */
public final class PropagationLatency {

    private static final String FLAG = "bench-propagation";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.err.println("usage: PropagationLatency SERVER_URL ADMIN_TOKEN SDK_KEY [clients] [changes]");
            System.exit(2);
        }
        String server = args[0].replaceAll("/+$", "");
        String token = args[1];
        int clientCount = args.length > 3 ? Integer.parseInt(args[3]) : 50;
        int changes = args.length > 4 ? Integer.parseInt(args[4]) : 200;

        ObjectNode flag = (ObjectNode) JSON.readTree("""
                {"key": "%s", "on": false, "variations": [false, true], "offVariation": 0,
                 "fallthrough": {"variation": 1}, "version": 0}""".formatted(FLAG));
        JsonNode existing = send(server, token, "GET", null);
        if (existing != null) flag = (ObjectNode) existing;
        else flag = (ObjectNode) send(server, token, "PUT", flag);

        List<RolloutClient> clients = new ArrayList<>();
        for (int i = 0; i < clientCount; i++) {
            clients.add(RolloutClient.builder(server, args[2])
                    .startWait(Duration.ofSeconds(10))
                    .build());
        }
        for (RolloutClient c : clients) {
            if (c.status() != RolloutClient.Status.LIVE
                    || c.version(FLAG) != flag.get("version").asLong()) {
                throw new IllegalStateException("a client did not connect, or does not have the flag");
            }
        }

        SplittableRandom random = new SplittableRandom(7);
        long[] each = new long[clientCount * changes];
        long[] last = new long[changes];
        for (int change = 0; change < changes; change++) {
            Thread.sleep(50 + random.nextInt(100)); // not back to back: each change is measured on its own
            flag.put("on", !flag.get("on").asBoolean());
            long start = System.nanoTime();
            flag = (ObjectNode) send(server, token, "PUT", flag);
            long version = flag.get("version").asLong();
            boolean[] seen = new boolean[clientCount];
            int waiting = clientCount;
            while (waiting > 0) {
                for (int i = 0; i < clientCount; i++) {
                    if (!seen[i] && clients.get(i).version(FLAG) >= version) {
                        seen[i] = true;
                        waiting--;
                        long t = System.nanoTime() - start;
                        each[change * clientCount + i] = t;
                        last[change] = Math.max(last[change], t);
                    }
                }
                if (System.nanoTime() - start > 10_000_000_000L) throw new IllegalStateException("change lost");
                LockSupport.parkNanos(50_000);
            }
        }
        clients.forEach(RolloutClient::close);

        System.out.printf(
                Locale.ROOT, "%d SDK clients, %d changes to one flag, sent one at a time:%n%n", clientCount, changes);
        System.out.println("| | p50 | p95 | p99 | max |");
        System.out.println("|---|---|---|---|---|");
        System.out.println(row("A client has the change", each));
        System.out.println(row("Every client has it", last));
    }

    private static String row(String what, long[] nanos) {
        long[] s = nanos.clone();
        Arrays.sort(s);
        return String.format(
                Locale.ROOT,
                "| %s | %s | %s | %s | %s |",
                what,
                ms(s[(int) Math.ceil(s.length * 0.50) - 1]),
                ms(s[(int) Math.ceil(s.length * 0.95) - 1]),
                ms(s[(int) Math.ceil(s.length * 0.99) - 1]),
                ms(s[s.length - 1]));
    }

    private static String ms(long nanos) {
        return String.format(Locale.ROOT, "%.1f ms", nanos / 1e6);
    }

    /** The admin API: GET (null if absent) or PUT (compare-and-set on the version in the body). */
    private static JsonNode send(String server, String token, String method, JsonNode body)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(server + "/api/flags/" + FLAG))
                .header("Authorization", "Bearer " + token)
                .header("X-Actor", "propagation benchmark")
                .header("Content-Type", "application/json");
        request = body == null
                ? request.GET()
                : request.method(method, HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        if (method.equals("GET") && response.statusCode() == 404) return null;
        if (response.statusCode() / 100 != 2) {
            throw new IOException(method + " " + FLAG + ": " + response.statusCode() + " " + response.body());
        }
        return JSON.readTree(response.body());
    }
}
