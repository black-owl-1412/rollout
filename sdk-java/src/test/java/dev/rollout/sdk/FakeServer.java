package dev.rollout.sdk;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** A stand-in for the server's /sdk/stream: sends a full copy on connect, then whatever the test pushes. */
final class FakeServer implements AutoCloseable {

    static final String KEY = "sdk-key-for-tests-only";

    private final HttpServer server;
    private final Set<Connection> connections = ConcurrentHashMap.newKeySet();
    final AtomicInteger connects = new AtomicInteger();
    volatile String snapshot = "{\"flags\":{},\"segments\":{}}";
    /** When false, a connection gets nothing at all, not even the full copy: a silently dead network path. */
    volatile boolean responsive = true;
    /** Bodies of the metric reports received; and the status to answer them with. */
    final java.util.List<String> reports = new java.util.concurrent.CopyOnWriteArrayList<>();

    volatile int eventsStatus = 202;

    private record Connection(OutputStream out, CountDownLatch done) {}

    FakeServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/sdk/stream", this::stream);
        server.createContext("/sdk/events", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (eventsStatus < 300) reports.add(body);
            exchange.sendResponseHeaders(eventsStatus, -1);
            exchange.close();
        });
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void stream(HttpExchange exchange) throws IOException {
        connects.incrementAndGet();
        if (!("Bearer " + KEY).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            exchange.sendResponseHeaders(401, -1);
            exchange.close();
            return;
        }
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, 0);
        Connection c = new Connection(exchange.getResponseBody(), new CountDownLatch(1));
        if (responsive) write(c, "put", snapshot);
        connections.add(c);
        try {
            c.done().await();
        } catch (InterruptedException ignored) {
            // shutting down
        } finally {
            exchange.close();
        }
    }

    void send(String event, String data) {
        connections.forEach(c -> write(c, event, data));
    }

    /** Ends every open stream, as a server restart would. */
    void dropConnections() {
        connections.forEach(c -> c.done().countDown());
        connections.clear();
    }

    private void write(Connection c, String event, String data) {
        try {
            c.out().write(("event:" + event + "\ndata:" + data + "\n\n").getBytes(StandardCharsets.UTF_8));
            c.out().flush();
        } catch (IOException e) {
            connections.remove(c);
            c.done().countDown();
        }
    }

    @Override
    public void close() {
        dropConnections();
        server.stop(0);
    }
}
