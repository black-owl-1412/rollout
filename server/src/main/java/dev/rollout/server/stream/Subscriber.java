package dev.rollout.server.stream;

import java.io.IOException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * One SDK connection. Events go through a bounded queue drained by the connection's own virtual thread, so a slow
 * client never delays the others: if it falls {@value #CAPACITY} events behind, it is disconnected, and it gets a
 * full copy of the flags when it reconnects.
 */
final class Subscriber {

    static final int CAPACITY = 256;

    /** An SSE event. A null name is a comment, used as a heartbeat. */
    record Event(String name, String data) {}

    private final SseEmitter emitter;
    private final Runnable onClose;
    private final BlockingQueue<Event> queue = new LinkedBlockingQueue<>(CAPACITY);
    private final AtomicBoolean closed = new AtomicBoolean();

    Subscriber(SseEmitter emitter, Runnable onClose) {
        this.emitter = emitter;
        this.onClose = onClose;
        emitter.onCompletion(this::close);
        emitter.onTimeout(this::close);
        emitter.onError(e -> close());
    }

    /** Sends {@code first} (the full copy), then everything queued since the subscriber was registered. */
    void start(Event first) {
        Thread.ofVirtual().name("sse-subscriber").start(() -> {
            try {
                send(first);
                while (!closed.get()) {
                    Event e = queue.poll(1, TimeUnit.SECONDS);
                    if (e != null) send(e);
                }
            } catch (IOException | IllegalStateException e) {
                // The client went away; the emitter's callbacks or the finally block clean up.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                close();
            }
        });
    }

    void offer(Event event) {
        if (!queue.offer(event)) close();
    }

    void close() {
        if (closed.compareAndSet(false, true)) {
            onClose.run();
            emitter.complete();
        }
    }

    private void send(Event e) throws IOException {
        if (e.name() == null) emitter.send(SseEmitter.event().comment(e.data()));
        else emitter.send(SseEmitter.event().name(e.name()).data(e.data()));
    }
}
