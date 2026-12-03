package dev.rollout.server.stream;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.rollout.server.Settings;
import dev.rollout.server.store.Store;
import dev.rollout.server.store.Store.Current;
import jakarta.annotation.PreDestroy;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * The SDK change stream (server-sent events). An SDK receives:
 *
 * <ul>
 *   <li>{@code put}: every flag and segment, on connecting and whenever this server may have missed changes;
 *   <li>{@code patch}: {@code {"kind":"flag","data":{...}}}, a created or changed flag or segment;
 *   <li>{@code delete}: {@code {"kind":"flag","key":"...","version":7}}.
 * </ul>
 *
 * An SDK applies a patch or delete only if its version is newer than what it has, which makes duplicates and the
 * overlap between the initial copy and the first patches harmless.
 */
@Component
public class Broadcaster {

    private final Set<Subscriber> subscribers = ConcurrentHashMap.newKeySet();
    private final Store store;
    private final ObjectMapper json;
    private final long timeoutMillis;

    public Broadcaster(Store store, ObjectMapper json, Settings settings) {
        this.store = store;
        this.json = json;
        this.timeoutMillis = settings.streamTimeout().toMillis();
    }

    public SseEmitter subscribe() {
        SseEmitter emitter = new SseEmitter(timeoutMillis);
        Subscriber[] self = new Subscriber[1];
        self[0] = new Subscriber(emitter, () -> subscribers.remove(self[0]));
        // Register before reading the copy: a change committed in between is then both in the copy and queued as a
        // patch (harmless, see above), instead of in neither.
        subscribers.add(self[0]);
        self[0].start(new Subscriber.Event("put", write(store.snapshot())));
        return emitter;
    }

    public void publish(Current change) {
        Subscriber.Event event = change.data() == null
                ? new Subscriber.Event(
                        "delete",
                        write(Map.of("kind", change.kind(), "key", change.key(), "version", change.version())))
                : new Subscriber.Event("patch", write(Map.of("kind", change.kind(), "data", change.data())));
        subscribers.forEach(s -> s.offer(event));
    }

    /** After this server lost its database notifications for a while: everyone gets a fresh full copy. */
    public void resync() {
        if (subscribers.isEmpty()) return;
        Subscriber.Event event = new Subscriber.Event("put", write(store.snapshot()));
        subscribers.forEach(s -> s.offer(event));
    }

    /** Keeps idle connections open through proxies, and finds dead ones. */
    @Scheduled(fixedDelayString = "${rollout.heartbeat-millis}")
    public void heartbeat() {
        Subscriber.Event event = new Subscriber.Event(null, "");
        subscribers.forEach(s -> s.offer(event));
    }

    public int subscribers() {
        return subscribers.size();
    }

    /** On shutdown, close the streams so SDKs reconnect (to another instance, behind a load balancer) at once. */
    @PreDestroy
    void closeAll() {
        subscribers.forEach(Subscriber::close);
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
