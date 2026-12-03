package dev.rollout.sdk;

import dev.rollout.core.Evaluator;
import dev.rollout.core.Model.Flag;
import dev.rollout.core.Model.Segment;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * The SDK's copy of the flags. Immutable: every change builds a new one and swaps it in, so evaluations read it
 * without locks. Versions are kept for deleted keys too, so an update older than a delete cannot bring a flag back.
 */
record FlagData(
        Map<String, Flag> flags, Map<String, Segment> segments, Map<String, Long> versions, Evaluator evaluator) {

    /** The JSON of a full copy: the stream's {@code put} event, and the cache file. */
    record Snapshot(Map<String, Flag> flags, Map<String, Segment> segments) {
        Snapshot {
            flags = flags == null ? Map.of() : flags;
            segments = segments == null ? Map.of() : segments;
        }
    }

    static final FlagData EMPTY = of(new Snapshot(Map.of(), Map.of()));

    /**
     * Identifies a flag's split (what decides who gets which variation in the fallthrough): it changes when the
     * salt, the variations or the fallthrough do, as the server's split does.
     */
    static int splitId(Flag f) {
        return Objects.hash(f.salt(), f.variations(), f.fallthrough());
    }

    static FlagData of(Snapshot s) {
        Map<String, Long> versions = new HashMap<>();
        s.flags().values().forEach(f -> versions.put("flag/" + f.key(), f.version()));
        s.segments().values().forEach(g -> versions.put("segment/" + g.key(), g.version()));
        return new FlagData(
                Map.copyOf(s.flags()), Map.copyOf(s.segments()), Map.copyOf(versions), new Evaluator(s.segments()));
    }

    Snapshot snapshot() {
        return new Snapshot(flags, segments);
    }

    /** This copy with the flag replaced, or this copy unchanged if it already has that version or a newer one. */
    FlagData put(Flag f) {
        if (!newer("flag/" + f.key(), f.version())) return this;
        Map<String, Flag> next = new HashMap<>(flags);
        next.put(f.key(), f);
        return new FlagData(Map.copyOf(next), segments, versions("flag/" + f.key(), f.version()), evaluator);
    }

    FlagData put(Segment g) {
        if (!newer("segment/" + g.key(), g.version())) return this;
        Map<String, Segment> next = new HashMap<>(segments);
        next.put(g.key(), g);
        return new FlagData(flags, Map.copyOf(next), versions("segment/" + g.key(), g.version()), new Evaluator(next));
    }

    FlagData delete(String kind, String key, long version) {
        String id = kind + "/" + key;
        if (!newer(id, version)) return this;
        if (kind.equals("flag")) {
            Map<String, Flag> next = new HashMap<>(flags);
            next.remove(key);
            return new FlagData(Map.copyOf(next), segments, versions(id, version), evaluator);
        }
        Map<String, Segment> next = new HashMap<>(segments);
        next.remove(key);
        return new FlagData(flags, Map.copyOf(next), versions(id, version), new Evaluator(next));
    }

    private boolean newer(String id, long version) {
        return version > versions.getOrDefault(id, 0L);
    }

    private Map<String, Long> versions(String id, long version) {
        Map<String, Long> next = new HashMap<>(versions);
        next.put(id, version);
        return Map.copyOf(next);
    }
}
