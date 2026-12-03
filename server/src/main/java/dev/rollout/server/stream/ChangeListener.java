package dev.rollout.server.stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.rollout.server.store.Store;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.jdbc.JdbcConnectionDetails;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Listens for the {@code NOTIFY} that every committed change sends, on a dedicated connection (a pooled one could be
 * handed back and lose the LISTEN), reads the changed flag or segment and hands it to the {@link Broadcaster}. If
 * the connection drops, notifications sent meanwhile are lost, so after reconnecting every SDK gets a full copy.
 */
@Component
public class ChangeListener implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(ChangeListener.class);

    private final JdbcConnectionDetails db;
    private final Store store;
    private final Broadcaster broadcaster;
    private final ObjectMapper json;
    private volatile boolean running;
    private volatile Connection connection;
    private Thread thread;

    public ChangeListener(JdbcConnectionDetails db, Store store, Broadcaster broadcaster, ObjectMapper json) {
        this.db = db;
        this.store = store;
        this.broadcaster = broadcaster;
        this.json = json;
    }

    @Override
    public void start() {
        running = true;
        thread = Thread.ofVirtual().name("change-listener").start(this::run);
    }

    @Override
    public void stop() {
        running = false;
        closeQuietly();
        if (thread != null) thread.interrupt();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void run() {
        long backoff = 100;
        while (running) {
            try (Connection c = DriverManager.getConnection(db.getJdbcUrl(), db.getUsername(), db.getPassword())) {
                connection = c;
                try (Statement s = c.createStatement()) {
                    s.execute("LISTEN " + Store.CHANNEL);
                }
                broadcaster.resync();
                backoff = 100;
                PGConnection pg = c.unwrap(PGConnection.class);
                while (running) {
                    PGNotification[] batch = pg.getNotifications(10_000);
                    if (batch == null) continue;
                    for (PGNotification n : batch) handle(n.getParameter());
                }
            } catch (SQLException e) {
                if (!running) return;
                log.warn("change listener lost its connection; retrying in {} ms: {}", backoff, e.getMessage());
                try {
                    Thread.sleep(backoff);
                } catch (InterruptedException ie) {
                    return;
                }
                backoff = Math.min(backoff * 2, 10_000);
            }
        }
    }

    private void handle(String payload) {
        try {
            JsonNode n = json.readTree(payload);
            Store.Kind kind = Store.Kind.valueOf(n.get("kind").asText());
            store.current(kind, n.get("key").asText()).ifPresent(broadcaster::publish);
        } catch (Exception e) {
            // One bad notification must not stop the stream; the next full copy repairs the SDKs.
            log.error("could not forward change {}", payload, e);
        }
    }

    private void closeQuietly() {
        try {
            Connection c = connection;
            if (c != null) c.close();
        } catch (SQLException ignored) {
            // shutting down
        }
    }
}
