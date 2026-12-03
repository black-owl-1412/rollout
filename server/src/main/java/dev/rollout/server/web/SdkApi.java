package dev.rollout.server.web;

import dev.rollout.server.store.Metrics;
import dev.rollout.server.store.Store;
import dev.rollout.server.store.Store.Snapshot;
import dev.rollout.server.stream.Broadcaster;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** What applications use (SDK key): read the flags, report metric sums. */
@RestController
@RequestMapping("/sdk")
public class SdkApi {

    private final Store store;
    private final Broadcaster broadcaster;
    private final Metrics metrics;

    public SdkApi(Store store, Broadcaster broadcaster, Metrics metrics) {
        this.store = store;
        this.broadcaster = broadcaster;
        this.metrics = metrics;
    }

    public record Events(List<Metrics.Summary> summaries) {}

    /** Metric sums since the SDK's last report. See {@link Metrics.Summary}. */
    @PostMapping("/events")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void events(@RequestBody Events events) {
        metrics.add(events.summaries() == null ? List.of() : events.summaries());
    }

    /** Every flag and segment, then every change as it happens. See {@link Broadcaster} for the events. */
    @GetMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream() {
        return broadcaster.subscribe();
    }

    /** The same copy as the stream's first event, for clients that poll instead of streaming. */
    @GetMapping("/flags")
    public Snapshot flags() {
        return store.snapshot();
    }
}
