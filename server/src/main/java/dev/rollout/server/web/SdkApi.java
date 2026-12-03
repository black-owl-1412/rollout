package dev.rollout.server.web;

import dev.rollout.server.store.Store;
import dev.rollout.server.store.Store.Snapshot;
import dev.rollout.server.stream.Broadcaster;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** What applications use (SDK key): read-only. */
@RestController
@RequestMapping("/sdk")
public class SdkApi {

    private final Store store;
    private final Broadcaster broadcaster;

    public SdkApi(Store store, Broadcaster broadcaster) {
        this.store = store;
        this.broadcaster = broadcaster;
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
