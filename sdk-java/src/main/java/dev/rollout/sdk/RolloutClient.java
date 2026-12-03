package dev.rollout.sdk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.rollout.core.Context;
import dev.rollout.core.Evaluation;
import dev.rollout.core.Model.Flag;
import dev.rollout.core.Model.Segment;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * Evaluates flags in memory, with no network call per evaluation. A background connection receives the flags and
 * every change (server-sent events); if it drops, the client keeps serving the flags it has and reconnects with
 * backoff. With a cache file, the last flags received survive restarts, so an application that starts while the
 * server is down still gets real values instead of defaults.
 *
 * <pre>{@code
 * RolloutClient flags = RolloutClient.builder("http://rollout:8080", sdkKey).cacheFile(Path.of("flags.json")).build();
 * if (flags.boolValue("new-checkout", Context.of(userId), false)) { ... }
 * }</pre>
 */
public final class RolloutClient implements AutoCloseable {

    public enum Status {
        /** No flags yet: evaluations return the default value. */
        CONNECTING,
        /** Connected and up to date. */
        LIVE,
        /** Serving the last flags received (or the cache file) while reconnecting. */
        STALE
    }

    private static final System.Logger log = System.getLogger(RolloutClient.class.getName());
    private static final ObjectMapper JSON = new ObjectMapper();

    private final URI streamUri;
    private final String sdkKey;
    private final Path cacheFile;
    private final Duration readTimeout;
    private final HttpClient http;
    private final CountDownLatch firstData = new CountDownLatch(1);

    private volatile FlagData data = FlagData.EMPTY;
    private volatile Status status = Status.CONNECTING;
    private volatile boolean closed;
    private volatile InputStream connection;
    private volatile long lastActivityNanos;
    private final Thread streamThread;
    private final Thread watchdog;

    private RolloutClient(Builder b) {
        this.streamUri = URI.create(b.serverUrl.replaceAll("/+$", "") + "/sdk/stream");
        this.sdkKey = b.sdkKey;
        this.cacheFile = b.cacheFile;
        this.readTimeout = b.readTimeout;
        this.http =
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        loadCache();
        streamThread = Thread.ofVirtual().name("rollout-stream").start(this::streamLoop);
        watchdog = Thread.ofVirtual().name("rollout-watchdog").start(this::watch);
    }

    public static Builder builder(String serverUrl, String sdkKey) {
        return new Builder(serverUrl, sdkKey);
    }

    public static final class Builder {
        private final String serverUrl;
        private final String sdkKey;
        private Path cacheFile;
        private Duration startWait = Duration.ofSeconds(5);
        private Duration readTimeout = Duration.ofSeconds(45);

        private Builder(String serverUrl, String sdkKey) {
            this.serverUrl = serverUrl;
            this.sdkKey = sdkKey;
        }

        /** Where to keep the last flags received, for starting while the server is unreachable. */
        public Builder cacheFile(Path file) {
            this.cacheFile = file;
            return this;
        }

        /** How long {@link #build()} waits for the first flags from the server (default 5 s). */
        public Builder startWait(Duration wait) {
            this.startWait = wait;
            return this;
        }

        /**
         * A connection silent for this long is considered dead and replaced (default 45 s; the server sends a
         * heartbeat every 15 s). Catches connections a network failure left open without an error.
         */
        public Builder readTimeout(Duration timeout) {
            this.readTimeout = timeout;
            return this;
        }

        /** Starts the client and waits up to {@code startWait} for the flags. Never fails because the server is down. */
        public RolloutClient build() {
            RolloutClient client = new RolloutClient(this);
            try {
                client.firstData.await(startWait.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return client;
        }
    }

    /** The variation for this context, with the reason. Never throws, and never waits for the network. */
    public Evaluation evaluate(String flagKey, Context context, Object defaultValue) {
        FlagData d = data;
        Flag flag = d.flags().get(flagKey);
        if (flag == null) {
            String why = status == Status.CONNECTING ? "no flags received yet" : "flag not found";
            return new Evaluation(defaultValue, null, Evaluation.Reason.ERROR, null, null, why + ": " + flagKey);
        }
        return d.evaluator().evaluate(flag, context, defaultValue);
    }

    public boolean boolValue(String flagKey, Context context, boolean defaultValue) {
        return evaluate(flagKey, context, defaultValue).value() instanceof Boolean b ? b : defaultValue;
    }

    public String stringValue(String flagKey, Context context, String defaultValue) {
        return evaluate(flagKey, context, defaultValue).value() instanceof String s ? s : defaultValue;
    }

    public double numberValue(String flagKey, Context context, double defaultValue) {
        return evaluate(flagKey, context, defaultValue).value() instanceof Number n ? n.doubleValue() : defaultValue;
    }

    public Status status() {
        return status;
    }

    /** The version of a flag this client has, or 0. For tests and for measuring how fast changes arrive. */
    public long version(String flagKey) {
        Flag f = data.flags().get(flagKey);
        return f == null ? 0 : f.version();
    }

    @Override
    public void close() {
        closed = true;
        closeConnection();
        streamThread.interrupt();
        watchdog.interrupt();
    }

    private void streamLoop() {
        int failures = 0;
        while (!closed) {
            try {
                HttpRequest request = HttpRequest.newBuilder(streamUri)
                        .header("Authorization", "Bearer " + sdkKey)
                        .header("Accept", "text/event-stream")
                        .timeout(Duration.ofSeconds(10))
                        .build();
                HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
                if (response.statusCode() != 200) {
                    response.body().close();
                    throw new IOException(
                            response.statusCode() == 401
                                    ? "the server refused the SDK key"
                                    : "HTTP " + response.statusCode());
                }
                lastActivityNanos = System.nanoTime();
                connection = response.body();
                SseParser parser = new SseParser(this::onEvent);
                try (BufferedReader reader =
                        new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        lastActivityNanos = System.nanoTime();
                        parser.line(line);
                    }
                } finally {
                    connection = null;
                }
                failures = status == Status.LIVE ? 0 : failures + 1; // a normal end (server restart, timeout)
            } catch (IOException e) {
                if (closed) return;
                failures++;
                log.log(System.Logger.Level.WARNING, "rollout stream: {0}; reconnecting", e.getMessage());
            } catch (InterruptedException e) {
                return;
            }
            if (status == Status.LIVE) status = Status.STALE;
            try {
                Thread.sleep(backoffMillis(failures));
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /** 0.5 s doubling up to 30 s, with jitter so a fleet of clients does not reconnect in lockstep. */
    static long backoffMillis(int failures) {
        long max = Math.min(30_000, 500L << Math.min(failures, 6));
        return max / 2 + ThreadLocalRandom.current().nextLong(max / 2 + 1);
    }

    private void onEvent(String event, String payload) {
        try {
            switch (event) {
                case "put" -> {
                    data = FlagData.of(JSON.readValue(payload, FlagData.Snapshot.class));
                    status = Status.LIVE;
                    firstData.countDown();
                }
                case "patch" -> {
                    JsonNode n = JSON.readTree(payload);
                    data = n.get("kind").asText().equals("flag")
                            ? data.put(JSON.treeToValue(n.get("data"), Flag.class))
                            : data.put(JSON.treeToValue(n.get("data"), Segment.class));
                }
                case "delete" -> {
                    JsonNode n = JSON.readTree(payload);
                    data = data.delete(
                            n.get("kind").asText(),
                            n.get("key").asText(),
                            n.get("version").asLong());
                }
                default -> {
                    return;
                }
            }
            saveCache();
        } catch (IOException | RuntimeException e) {
            // A malformed event is skipped; the next full copy (every reconnect) repairs anything missed.
            log.log(System.Logger.Level.ERROR, "rollout stream: could not apply a " + event + " event", e);
        }
    }

    private void watch() {
        while (!closed) {
            try {
                Thread.sleep(Math.max(50, readTimeout.toMillis() / 4));
            } catch (InterruptedException e) {
                return;
            }
            if (connection != null && System.nanoTime() - lastActivityNanos > readTimeout.toNanos()) {
                log.log(System.Logger.Level.WARNING, "rollout stream: silent for {0}; reconnecting", readTimeout);
                closeConnection();
            }
        }
    }

    private void closeConnection() {
        InputStream c = connection;
        connection = null;
        if (c != null) {
            try {
                c.close(); // unblocks the reading thread
            } catch (IOException ignored) {
                // already closed
            }
        }
    }

    private void loadCache() {
        if (cacheFile == null || !Files.exists(cacheFile)) return;
        try {
            data = FlagData.of(JSON.readValue(cacheFile.toFile(), FlagData.Snapshot.class));
            status = Status.STALE;
        } catch (IOException | RuntimeException e) {
            log.log(System.Logger.Level.WARNING, "rollout: ignoring unreadable cache file " + cacheFile, e);
        }
    }

    /** Written to a temporary file and moved into place, so a crash mid-write never leaves half a file. */
    private void saveCache() {
        if (cacheFile == null) return;
        try {
            Path tmp = cacheFile.resolveSibling(cacheFile.getFileName() + ".tmp");
            JSON.writeValue(tmp.toFile(), data.snapshot());
            Files.move(tmp, cacheFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            log.log(System.Logger.Level.WARNING, "rollout: could not write the cache file " + cacheFile, e);
        }
    }
}
