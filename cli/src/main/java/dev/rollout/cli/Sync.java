package dev.rollout.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.rollout.core.Model.Flag;
import dev.rollout.core.Model.Segment;
import dev.rollout.core.Validator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * What it takes to make the server match the files, and doing it.
 *
 * <p>The files manage the fields they contain. A field left out keeps its value on the server, or for a new flag its
 * default: off, serving the off variation to everyone. This is what makes the files work alongside the dashboard and
 * the rollout guard. Leave {@code on} out and the dashboard's kill switch stays in charge; leave {@code fallthrough}
 * out of a flag that guarded rollouts move, as you would leave {@code replicas} out of a Kubernetes manifest when an
 * autoscaler sets it. To empty a list, write it empty: {@code rules: []}.
 *
 * <p>Flags and segments that are only on the server are left alone, unless pruning is asked for.
 */
public final class Sync {

    public enum Action {
        CREATE("created"),
        UPDATE("updated"),
        DELETE("deleted");

        private final String done;

        Action(String done) {
            this.done = done;
        }
    }

    /**
     * One write. {@code body} is the whole document to send (null for a delete), {@code version} the one it was read at:
     * the server refuses the write if the document changed since. {@code fields} are the fields an update changes,
     * with their old and new values.
     */
    public record Change(
            Action action, String kind, String key, Map<String, Diff> fields, JsonNode body, long version) {
        @Override
        public String toString() {
            return kind + " " + key + ": " + action.name().toLowerCase();
        }
    }

    public record Diff(JsonNode before, JsonNode after) {}

    /** {@code problems}: why the files cannot be applied (nothing is sent if there are any). */
    public record Plan(List<Change> changes, int unchangedFlags, int unchangedSegments, List<String> problems) {}

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> FLAG_FIELDS =
            List.of("on", "salt", "variations", "offVariation", "targets", "rules", "fallthrough");
    private static final List<String> SEGMENT_FIELDS = List.of("included", "excluded", "rules");

    private Sync() {}

    public static Plan plan(FlagFiles.Desired desired, List<Flag> flagsNow, List<Segment> segmentsNow, boolean prune) {
        Map<String, Flag> flags = byKey(flagsNow, Flag::key);
        Map<String, Segment> segments = byKey(segmentsNow, Segment::key);
        List<String> problems = new ArrayList<>();
        List<Change> segmentWrites = new ArrayList<>();
        List<Change> flagWrites = new ArrayList<>();
        List<Change> flagDeletes = new ArrayList<>();
        List<Change> segmentDeletes = new ArrayList<>();
        int unchangedFlags = 0;
        int unchangedSegments = 0;

        // Segments the flags may refer to once the plan is applied.
        Set<String> segmentKeys = new HashSet<>(desired.segments().keySet());
        if (!prune) segmentKeys.addAll(segments.keySet());

        for (var e : desired.segments().entrySet()) {
            String key = e.getKey();
            Segment now = segments.get(key);
            ObjectNode doc = merge(now == null ? JSON.createObjectNode() : JSON.valueToTree(now), e.getValue(), key);
            Segment wanted = JSON.convertValue(doc, Segment.class);
            Validator.segment(wanted).forEach(p -> problems.add("segment " + key + ": " + p));
            Change c = change("segment", key, now, doc, SEGMENT_FIELDS, now == null ? 0 : now.version());
            if (c == null) unchangedSegments++;
            else segmentWrites.add(c);
        }
        for (var e : desired.flags().entrySet()) {
            String key = e.getKey();
            Flag now = flags.get(key);
            ObjectNode base = now == null ? JSON.createObjectNode().put("on", false) : JSON.valueToTree(now);
            ObjectNode doc = merge(base, e.getValue(), key);
            if (now == null && !doc.has("fallthrough")) {
                doc.putObject("fallthrough")
                        .put("variation", doc.path("offVariation").asInt(0));
            }
            Flag wanted = JSON.convertValue(doc, Flag.class);
            Validator.flag(wanted, segmentKeys).forEach(p -> problems.add("flag " + key + ": " + p));
            Change c = change("flag", key, now, doc, FLAG_FIELDS, now == null ? 0 : now.version());
            if (c == null) unchangedFlags++;
            else flagWrites.add(c);
        }
        if (prune) {
            for (Flag f : flags.values()) {
                if (!desired.flags().containsKey(f.key())) {
                    flagDeletes.add(new Change(Action.DELETE, "flag", f.key(), Map.of(), null, f.version()));
                }
            }
            for (Segment s : segments.values()) {
                if (!desired.segments().containsKey(s.key())) {
                    segmentDeletes.add(new Change(Action.DELETE, "segment", s.key(), Map.of(), null, s.version()));
                }
            }
        }
        // Segments are written before the flags that use them, and deleted after the flags that used them.
        List<Change> changes = new ArrayList<>(segmentWrites);
        changes.addAll(flagWrites);
        changes.addAll(flagDeletes);
        changes.addAll(segmentDeletes);
        return new Plan(changes, unchangedFlags, unchangedSegments, problems);
    }

    /** The current document with the fields written in the file put over it. */
    private static ObjectNode merge(ObjectNode current, ObjectNode file, String key) {
        ObjectNode doc = current.deepCopy();
        for (Iterator<Map.Entry<String, JsonNode>> it = file.fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> field = it.next();
            doc.set(field.getKey(), field.getValue());
        }
        doc.put("key", key);
        doc.remove("version");
        return doc;
    }

    /** Null if nothing changes. Compared as the model normalises them: absent lists are empty, and so on. */
    private static Change change(
            String kind, String key, Object now, ObjectNode doc, List<String> fields, long version) {
        Class<?> type = kind.equals("flag") ? Flag.class : Segment.class;
        JsonNode wanted = JSON.valueToTree(JSON.convertValue(doc, type));
        JsonNode before = now == null ? null : JSON.valueToTree(now);
        if (before == null) {
            return new Change(Action.CREATE, kind, key, Map.of(), withVersion(wanted, 0), 0);
        }
        Map<String, Diff> diffs = new LinkedHashMap<>();
        for (String f : fields) {
            if (!Objects.equals(before.get(f), wanted.get(f))) diffs.put(f, new Diff(before.get(f), wanted.get(f)));
        }
        return diffs.isEmpty()
                ? null
                : new Change(Action.UPDATE, kind, key, diffs, withVersion(wanted, version), version);
    }

    private static JsonNode withVersion(JsonNode doc, long version) {
        return ((ObjectNode) doc.deepCopy()).put("version", version);
    }

    private static <T> Map<String, T> byKey(List<T> items, Function<T, String> key) {
        return items.stream().collect(Collectors.toMap(key, Function.identity(), (a, b) -> a, TreeMap::new));
    }

    /** One line per change, and the changed values of each updated field. */
    public static List<String> describe(Plan plan) {
        List<String> lines = new ArrayList<>();
        for (Change c : plan.changes()) {
            lines.add(c.toString()
                    + (c.fields().isEmpty()
                            ? ""
                            : " " + String.join(", ", c.fields().keySet())));
            c.fields().forEach((field, d) -> lines.add("    " + field + ": " + d.before() + " -> " + d.after()));
        }
        return lines;
    }

    /**
     * Sends the changes in order, stopping at the first one refused. Applying the same files again is safe: what was
     * done shows as unchanged.
     */
    public static int apply(Plan plan, AdminClient client, Consumer<String> out) {
        int done = 0;
        for (Change c : plan.changes()) {
            try {
                String what = c.kind() + " " + c.key() + ": " + c.action().done;
                if (c.action() == Action.DELETE) {
                    client.delete(c.kind(), c.key(), c.version());
                    out.accept(what);
                } else {
                    JsonNode stored = client.put(c.kind(), c.key(), c.body());
                    out.accept(what + ", now version " + stored.path("version").asLong());
                }
                done++;
            } catch (AdminClient.Refused e) {
                out.accept(c + " refused: " + e.getMessage());
                break;
            }
        }
        return done;
    }
}
