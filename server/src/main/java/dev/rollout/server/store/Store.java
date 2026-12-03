package dev.rollout.server.store;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.rollout.core.Model.Clause;
import dev.rollout.core.Model.Flag;
import dev.rollout.core.Model.Op;
import dev.rollout.core.Model.Segment;
import dev.rollout.core.Model.Serve;
import dev.rollout.core.Validator;
import dev.rollout.server.ApiException;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Flags, segments and the audit log. Every write is one transaction that locks the row, checks the version the
 * caller read, validates, writes the audit entry, and queues a NOTIFY that Postgres delivers only if the transaction
 * commits. Every server instance listens for it ({@link dev.rollout.server.stream.ChangeListener}) and pushes the
 * change to its own SDK connections, so the database is the only thing instances share.
 */
@Repository
public class Store {

    public static final String CHANNEL = "rollout_changes";

    public enum Kind {
        flag,
        segment
    }

    /** What an SDK receives on connecting: every live flag and segment. */
    public record Snapshot(Map<String, Flag> flags, Map<String, Segment> segments) {}

    /** The current state of a flag or segment for the change stream: its document, or null if it was deleted. */
    public record Current(Kind kind, String key, long version, Object data) {}

    public record AuditEntry(
            long id,
            OffsetDateTime at,
            String actor,
            String kind,
            String key,
            String action,
            long version,
            Object before,
            Object after,
            String note) {}

    /** A row as locked for a write. {@code splitSince} is only meaningful for flags. */
    record Row(long version, boolean deleted, String data, long splitSince) {}

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public Store(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public List<Flag> flags() {
        return jdbc.sql("select data::text from flag where not deleted order by key")
                .query((rs, i) -> read(rs.getString(1), Flag.class))
                .list();
    }

    public Optional<Flag> flag(String key) {
        return jdbc.sql("select data::text from flag where key = ? and not deleted")
                .param(key)
                .query((rs, i) -> read(rs.getString(1), Flag.class))
                .optional();
    }

    public List<Segment> segments() {
        return jdbc.sql("select data::text from segment where not deleted order by key")
                .query((rs, i) -> read(rs.getString(1), Segment.class))
                .list();
    }

    public Optional<Segment> segment(String key) {
        return jdbc.sql("select data::text from segment where key = ? and not deleted")
                .param(key)
                .query((rs, i) -> read(rs.getString(1), Segment.class))
                .optional();
    }

    /** Flags and segments from one consistent read, so an SDK never gets a flag without a segment it uses. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Snapshot snapshot() {
        Map<String, Flag> flags = new LinkedHashMap<>();
        flags().forEach(f -> flags.put(f.key(), f));
        Map<String, Segment> segments = new LinkedHashMap<>();
        segments().forEach(s -> segments.put(s.key(), s));
        return new Snapshot(flags, segments);
    }

    /** Creates ({@code expectedVersion} 0) or replaces a flag. Returns it as stored, with its new version. */
    @Transactional
    public Flag putFlag(Flag flag, long expectedVersion, String actor) {
        Optional<Row> row = lockFlag(flag.key());
        Flag before = live(row, Flag.class, Kind.flag, flag.key(), expectedVersion);
        Set<String> segments = lockSegments(segmentsUsedBy(flag));
        List<String> problems = Validator.flag(flag, segments);
        if (!problems.isEmpty()) throw ApiException.invalid(problems);

        long version = row.map(Row::version).orElse(0L) + 1;
        Flag stored = flag.withVersion(version);
        boolean sameSplit = before != null
                && Objects.equals(before.fallthrough(), stored.fallthrough())
                && before.variations().equals(stored.variations())
                && before.salt().equals(stored.salt());
        if (!sameSplit && rolloutRunning(flag.key())) {
            throw ApiException.conflict("a guarded rollout controls the variations, salt and fallthrough of "
                    + flag.key() + "; abort it before changing them");
        }
        long splitSince = sameSplit ? row.get().splitSince() : version;
        try {
            if (row.isPresent()) {
                jdbc.sql("""
                                update flag set version = ?, deleted = false, data = cast(? as jsonb), split_since = ?,
                                       updated_at = now()
                                where key = ?""")
                        .params(version, write(stored), splitSince, flag.key())
                        .update();
            } else {
                jdbc.sql("insert into flag (key, version, data, split_since) values (?, ?, cast(? as jsonb), ?)")
                        .params(flag.key(), version, write(stored), splitSince)
                        .update();
            }
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("flag " + flag.key() + " was just created by someone else; reload");
        }
        audit(actor, Kind.flag, flag.key(), before == null ? "create" : "update", version, before, stored, null);
        notifyChange(Kind.flag, flag.key());
        return stored;
    }

    @Transactional
    public void deleteFlag(String key, long expectedVersion, String actor) {
        Optional<Row> row = lockFlag(key);
        Flag before = live(row, Flag.class, Kind.flag, key, expectedVersion);
        if (before == null) throw ApiException.notFound("no flag called " + key);
        if (rolloutRunning(key)) throw ApiException.conflict("abort the guarded rollout of " + key + " first");
        long version = expectedVersion + 1;
        jdbc.sql("update flag set deleted = true, version = ?, updated_at = now() where key = ?")
                .params(version, key)
                .update();
        audit(actor, Kind.flag, key, "delete", version, before, null, null);
        notifyChange(Kind.flag, key);
    }

    @Transactional
    public Segment putSegment(Segment segment, long expectedVersion, String actor) {
        Optional<Row> row = lockSegment(segment.key());
        Segment before = live(row, Segment.class, Kind.segment, segment.key(), expectedVersion);
        List<String> problems = Validator.segment(segment);
        if (!problems.isEmpty()) throw ApiException.invalid(problems);

        long version = row.map(Row::version).orElse(0L) + 1;
        Segment stored = segment.withVersion(version);
        try {
            if (row.isPresent()) {
                jdbc.sql("""
                                update segment set version = ?, deleted = false, data = cast(? as jsonb), updated_at = now()
                                where key = ?""").params(version, write(stored), segment.key()).update();
            } else {
                jdbc.sql("insert into segment (key, version, data) values (?, ?, cast(? as jsonb))")
                        .params(segment.key(), version, write(stored))
                        .update();
            }
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("segment " + segment.key() + " was just created by someone else; reload");
        }
        audit(actor, Kind.segment, segment.key(), before == null ? "create" : "update", version, before, stored, null);
        notifyChange(Kind.segment, segment.key());
        return stored;
    }

    /**
     * Refused while a flag uses the segment. The segment row is locked first; a flag being saved with a reference to
     * it holds a FOR SHARE lock on it, so the two cannot both succeed.
     */
    @Transactional
    public void deleteSegment(String key, long expectedVersion, String actor) {
        Optional<Row> row = lockSegment(key);
        Segment before = live(row, Segment.class, Kind.segment, key, expectedVersion);
        if (before == null) throw ApiException.notFound("no segment called " + key);
        List<String> users = flags().stream()
                .filter(f -> segmentsUsedBy(f).contains(key))
                .map(Flag::key)
                .toList();
        if (!users.isEmpty()) {
            throw ApiException.conflict("segment " + key + " is used by " + String.join(", ", users));
        }
        long version = expectedVersion + 1;
        jdbc.sql("update segment set deleted = true, version = ?, updated_at = now() where key = ?")
                .params(version, key)
                .update();
        audit(actor, Kind.segment, key, "delete", version, before, null, null);
        notifyChange(Kind.segment, key);
    }

    /** The live flag, locked until the end of the caller's transaction. */
    public Flag lockLiveFlag(String key) {
        return lockFlag(key)
                .filter(r -> !r.deleted())
                .map(r -> read(r.data(), Flag.class))
                .orElseThrow(() -> ApiException.notFound("no flag called " + key));
    }

    /**
     * Replaces a flag's fallthrough on behalf of the server itself (the rollout guard), bypassing the guardrail that
     * stops people from changing a split a guarded rollout controls. Starts a new split. Joins the caller's
     * transaction.
     */
    @Transactional
    public Flag setFallthrough(String key, Serve fallthrough, String actor, String note) {
        Row row = lockFlag(key)
                .filter(r -> !r.deleted())
                .orElseThrow(() -> ApiException.notFound("no flag called " + key));
        Flag before = read(row.data(), Flag.class);
        long version = row.version() + 1;
        Flag stored = before.withFallthrough(fallthrough).withVersion(version);
        jdbc.sql(
                        "update flag set version = ?, data = cast(? as jsonb), split_since = ?, updated_at = now() where key = ?")
                .params(version, write(stored), version, key)
                .update();
        audit(actor, Kind.flag, key, "update", version, before, stored, note);
        notifyChange(Kind.flag, key);
        return stored;
    }

    /** The version since which the flag's split is unchanged: experiment data counts from there. */
    public long splitSince(String key) {
        return jdbc.sql("select split_since from flag where key = ? and not deleted")
                .param(key)
                .query(Long.class)
                .optional()
                .orElseThrow(() -> ApiException.notFound("no flag called " + key));
    }

    private boolean rolloutRunning(String key) {
        return jdbc.sql("select exists (select 1 from rollout where flag_key = ? and status = 'RUNNING')")
                .param(key)
                .query(Boolean.class)
                .single();
    }

    /** What to push to SDKs after a change notification. Empty if the key never existed. */
    public Optional<Current> current(Kind kind, String key) {
        Class<?> type = kind == Kind.flag ? Flag.class : Segment.class;
        return jdbc.sql("select version, deleted, data::text from " + kind + " where key = ?")
                .param(key)
                .query((rs, i) ->
                        new Current(kind, key, rs.getLong(1), rs.getBoolean(2) ? null : read(rs.getString(3), type)))
                .optional();
    }

    public List<AuditEntry> audit(String kind, String key, int limit) {
        return jdbc.sql("""
                        select id, at, actor, kind, key, action, version, before::text, after::text, note
                        from audit
                        where (cast(:kind as text) is null or kind = :kind)
                          and (cast(:key as text) is null or key = :key)
                        order by id desc
                        limit :limit""")
                .param("kind", kind)
                .param("key", key)
                .param("limit", Math.max(1, Math.min(limit, 500)))
                .query((rs, i) -> new AuditEntry(
                        rs.getLong(1),
                        rs.getObject(2, OffsetDateTime.class),
                        rs.getString(3),
                        rs.getString(4),
                        rs.getString(5),
                        rs.getString(6),
                        rs.getLong(7),
                        tree(rs.getString(8)),
                        tree(rs.getString(9)),
                        rs.getString(10)))
                .list();
    }

    void audit(
            String actor,
            Kind kind,
            String key,
            String action,
            long version,
            Object before,
            Object after,
            String note) {
        jdbc.sql("""
                        insert into audit (actor, kind, key, action, version, before, after, note)
                        values (?, ?, ?, ?, ?, cast(? as jsonb), cast(? as jsonb), ?)""")
                .params(actor, kind.name(), key, action, version, write(before), write(after), note)
                .update();
    }

    Optional<Row> lockFlag(String key) {
        return jdbc.sql("select version, deleted, data::text, split_since from flag where key = ? for update")
                .param(key)
                .query((rs, i) -> new Row(rs.getLong(1), rs.getBoolean(2), rs.getString(3), rs.getLong(4)))
                .optional();
    }

    private Optional<Row> lockSegment(String key) {
        return jdbc.sql("select version, deleted, data::text from segment where key = ? for update")
                .param(key)
                .query((rs, i) -> new Row(rs.getLong(1), rs.getBoolean(2), rs.getString(3), 0))
                .optional();
    }

    /**
     * Checks that the caller read the version that is current (0 if there is no live document) and returns the live
     * document, or null.
     */
    private <T> T live(Optional<Row> row, Class<T> type, Kind kind, String key, long expected) {
        Optional<Row> live = row.filter(r -> !r.deleted());
        long current = live.map(Row::version).orElse(0L);
        if (current != expected) {
            throw ApiException.conflict(
                    current == 0
                            ? kind + " " + key + " does not exist; to create it, send version 0"
                            : kind + " " + key + " is at version " + current + ", not " + expected
                                    + ": it changed since you read it; reload and retry");
        }
        return live.map(r -> read(r.data(), type)).orElse(null);
    }

    /** Locks the segments a flag uses, FOR SHARE (see {@link #deleteSegment}). Returns those that exist. */
    private Set<String> lockSegments(Set<String> keys) {
        if (keys.isEmpty()) return Set.of();
        return new HashSet<>(jdbc.sql("select key from segment where key = any(?) and not deleted for share")
                .param(keys.toArray(String[]::new))
                .query(String.class)
                .list());
    }

    static Set<String> segmentsUsedBy(Flag flag) {
        Set<String> keys = new TreeSet<>();
        flag.rules().forEach(r -> {
            for (Clause c : r.clauses()) {
                if (c.op() == Op.segmentMatch) c.values().forEach(v -> keys.add(String.valueOf(v)));
            }
        });
        return keys;
    }

    /** Postgres holds the notification until commit and drops it on rollback. */
    void notifyChange(Kind kind, String key) {
        jdbc.sql("select pg_notify(?, ?)")
                .params(CHANNEL, write(Map.of("kind", kind.name(), "key", key)))
                .query(Object.class)
                .single();
    }

    <T> T read(String doc, Class<T> type) {
        try {
            return json.readValue(doc, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("corrupted " + type.getSimpleName() + " document", e);
        }
    }

    private Object tree(String doc) {
        return doc == null ? null : read(doc, Object.class);
    }

    String write(Object value) {
        if (value == null) return null;
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
