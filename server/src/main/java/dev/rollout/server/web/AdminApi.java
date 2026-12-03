package dev.rollout.server.web;

import dev.rollout.core.Model.Flag;
import dev.rollout.core.Model.Segment;
import dev.rollout.server.ApiException;
import dev.rollout.server.Auth;
import dev.rollout.server.store.Store;
import dev.rollout.server.store.Store.AuditEntry;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Flags, segments and the audit log, for the dashboard and the git sync (admin token).
 *
 * <p>Writes are compare-and-set: the body's {@code version} is the version the caller read (0 to create), and a
 * write against anything else is refused with 409, so two people editing the same flag cannot overwrite each other.
 */
@RestController
@RequestMapping("/api")
public class AdminApi {

    private final Store store;

    public AdminApi(Store store) {
        this.store = store;
    }

    @GetMapping("/flags")
    public List<Flag> flags() {
        return store.flags();
    }

    @GetMapping("/flags/{key}")
    public Flag flag(@PathVariable String key) {
        return store.flag(key).orElseThrow(() -> ApiException.notFound("no flag called " + key));
    }

    @PutMapping("/flags/{key}")
    public Flag putFlag(@PathVariable String key, @RequestBody Flag flag, @RequestAttribute(Auth.ACTOR) String actor) {
        if (flag.key() != null && !flag.key().equals(key)) {
            throw ApiException.badRequest("the body is for flag " + flag.key() + ", the URL for " + key);
        }
        Flag keyed = new Flag(
                key,
                flag.salt(),
                flag.on(),
                flag.variations(),
                flag.offVariation(),
                flag.targets(),
                flag.rules(),
                flag.fallthrough(),
                flag.version());
        return store.putFlag(keyed, flag.version(), actor);
    }

    @DeleteMapping("/flags/{key}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteFlag(
            @PathVariable String key, @RequestParam long version, @RequestAttribute(Auth.ACTOR) String actor) {
        store.deleteFlag(key, version, actor);
    }

    @GetMapping("/segments")
    public List<Segment> segments() {
        return store.segments();
    }

    @GetMapping("/segments/{key}")
    public Segment segment(@PathVariable String key) {
        return store.segment(key).orElseThrow(() -> ApiException.notFound("no segment called " + key));
    }

    @PutMapping("/segments/{key}")
    public Segment putSegment(
            @PathVariable String key, @RequestBody Segment segment, @RequestAttribute(Auth.ACTOR) String actor) {
        if (segment.key() != null && !segment.key().equals(key)) {
            throw ApiException.badRequest("the body is for segment " + segment.key() + ", the URL for " + key);
        }
        Segment keyed = new Segment(key, segment.included(), segment.excluded(), segment.rules(), segment.version());
        return store.putSegment(keyed, segment.version(), actor);
    }

    @DeleteMapping("/segments/{key}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteSegment(
            @PathVariable String key, @RequestParam long version, @RequestAttribute(Auth.ACTOR) String actor) {
        store.deleteSegment(key, version, actor);
    }

    /** Newest first. Filter by {@code kind} (flag, segment) and {@code key}. */
    @GetMapping("/audit")
    public List<AuditEntry> audit(
            @RequestParam(required = false) String kind,
            @RequestParam(required = false) String key,
            @RequestParam(defaultValue = "50") int limit) {
        return store.audit(kind, key, limit);
    }
}
