package dev.rollout.server.stream;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

class SubscriberTest {

    /** An emitter whose client never reads: every send blocks. */
    static final class StuckEmitter extends SseEmitter {
        final CountDownLatch never = new CountDownLatch(1);

        @Override
        public void send(SseEventBuilder builder) {
            try {
                never.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Test
    void aClientThatStopsReadingIsDisconnectedInsteadOfBufferedForever() throws Exception {
        StuckEmitter emitter = new StuckEmitter();
        CountDownLatch closed = new CountDownLatch(1);
        Subscriber s = new Subscriber(emitter, closed::countDown);
        s.start(new Subscriber.Event("put", "{}"));

        for (int i = 0; i < Subscriber.CAPACITY; i++) s.offer(new Subscriber.Event("patch", "{}"));
        assertThat(closed.getCount()).isEqualTo(1);
        s.offer(new Subscriber.Event("patch", "{}"));
        assertThat(closed.await(1, TimeUnit.SECONDS)).isTrue();
        emitter.never.countDown();
    }

    @Test
    void closingTwiceRunsTheCleanupOnce() {
        AtomicBoolean twice = new AtomicBoolean();
        CountDownLatch once = new CountDownLatch(1);
        Subscriber s = new Subscriber(new SseEmitter(), () -> {
            if (once.getCount() == 0) twice.set(true);
            once.countDown();
        });
        s.close();
        s.close();
        assertThat(twice).isFalse();
    }
}
