package dev.rollout.cli;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLParser;
import dev.rollout.core.Model;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Reads the YAML flag files of a directory (and its subdirectories). A file has a {@code flags:} and/or a
 * {@code segments:} section, each a map from key to the same document the admin API takes, minus the key and
 * version. A field left out is not managed by the files: see {@link Sync}.
 *
 * <pre>
 * flags:
 *   new-checkout:
 *     variations: [false, true]
 *     rules:
 *       - id: staff
 *         clauses: [{ op: segmentMatch, values: [staff] }]
 *         serve: { variation: 1 }
 * </pre>
 *
 * Unlike the server, which ignores unknown fields for compatibility, the files are checked strictly: a misspelt
 * {@code fallthru} must be an error, not a flag that silently keeps its old value.
 */
public final class FlagFiles {

    /** Per key, the fields written in the files. */
    public record Desired(Map<String, ObjectNode> flags, Map<String, ObjectNode> segments) {}

    /** The files cannot be used; nothing was sent. */
    public static final class Invalid extends Exception {
        private final List<String> problems;

        Invalid(List<String> problems) {
            super(String.join("\n", problems));
            this.problems = List.copyOf(problems);
        }

        public List<String> problems() {
            return problems;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    private abstract static class Strict {}

    /**
     * Only {@code true} and {@code false} are booleans. YAML 1.1 also reads yes, no, on, off, y and n as booleans, so
     * {@code values: [FR, NO]} would compare countries with false: Norway would silently stop matching.
     */
    private static final ObjectMapper YAML = new ObjectMapper(YAMLFactory.builder()
                    .enable(YAMLParser.Feature.PARSE_BOOLEAN_LIKE_WORDS_AS_STRINGS)
                    .build())
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

    /** Reads the documents with every model type strict about unknown fields (mix-ins override their annotations). */
    private static final ObjectMapper STRICT = YAML.copy();

    static {
        for (Class<?> type : Model.class.getDeclaredClasses()) {
            if (type.isRecord()) STRICT.addMixIn(type, Strict.class);
        }
    }

    private FlagFiles() {}

    public static Desired load(Path dir) throws Invalid, IOException {
        List<Path> files;
        try (Stream<Path> walk = Files.walk(dir)) {
            files = walk.filter(
                            p -> p.toString().endsWith(".yaml") || p.toString().endsWith(".yml"))
                    .sorted()
                    .toList();
        }
        List<String> problems = new ArrayList<>();
        if (files.isEmpty()) problems.add(dir + ": no .yaml or .yml files");
        Map<String, ObjectNode> flags = new TreeMap<>();
        Map<String, ObjectNode> segments = new TreeMap<>();
        Map<String, String> definedIn = new HashMap<>(); // "flag x" -> the file, for duplicates
        for (Path file : files) {
            String name = dir.relativize(file).toString();
            JsonNode root;
            try {
                root = YAML.readTree(file.toFile());
            } catch (JacksonException e) {
                problems.add(name + ": " + e.getOriginalMessage());
                continue;
            }
            if (root == null || root.isMissingNode() || root.isNull()) continue; // an empty file
            if (!root.isObject()) {
                problems.add(name + ": expected flags: and/or segments: at the top level");
                continue;
            }
            for (Iterator<String> it = root.fieldNames(); it.hasNext(); ) {
                String section = it.next();
                switch (section) {
                    case "flags" -> read(name, "flag", root.get(section), Model.Flag.class, flags, definedIn, problems);
                    case "segments" ->
                        read(name, "segment", root.get(section), Model.Segment.class, segments, definedIn, problems);
                    default -> problems.add(name + ": unknown section " + section + " (expected flags or segments)");
                }
            }
        }
        if (!problems.isEmpty()) throw new Invalid(problems);
        return new Desired(flags, segments);
    }

    private static void read(
            String name,
            String kind,
            JsonNode section,
            Class<?> type,
            Map<String, ObjectNode> into,
            Map<String, String> definedIn,
            List<String> problems) {
        if (section == null || section.isNull()) return;
        if (!section.isObject()) {
            problems.add(name + ": " + kind + "s must map each key to its fields");
            return;
        }
        for (Iterator<Map.Entry<String, JsonNode>> it = section.fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> e = it.next();
            String key = e.getKey();
            String where = name + ": " + kind + " " + key;
            if (!e.getValue().isObject()) {
                problems.add(where + ": expected its fields");
                continue;
            }
            ObjectNode doc = (ObjectNode) e.getValue();
            if (doc.has("key") || doc.has("version")) {
                problems.add(where + ": key and version are not written in the files (the key is the name above,"
                        + " the version is the server's)");
                continue;
            }
            List<String> nulls = new ArrayList<>();
            doc.properties().forEach(f -> {
                if (f.getValue().isNull()) nulls.add(f.getKey());
            });
            if (!nulls.isEmpty()) {
                problems.add(where + ": " + String.join(", ", nulls) + ": write a value, or leave the field out");
                continue;
            }
            try {
                STRICT.treeToValue(doc, type);
            } catch (JsonMappingException ex) {
                problems.add(where + ": " + describe(ex));
                continue;
            } catch (JacksonException ex) {
                problems.add(where + ": " + ex.getOriginalMessage());
                continue;
            }
            String first = definedIn.putIfAbsent(kind + " " + key, name);
            if (first != null) {
                problems.add(where + ": also defined in " + first);
                continue;
            }
            into.put(key, doc);
        }
    }

    /** "rules[0].clauses[1]: unknown field attr", rather than Jackson's paragraph. */
    static String describe(JsonMappingException e) {
        StringBuilder path = new StringBuilder();
        List<JsonMappingException.Reference> refs = e.getPath();
        int last = e instanceof UnrecognizedPropertyException ? refs.size() - 1 : refs.size();
        for (int i = 0; i < last; i++) {
            JsonMappingException.Reference r = refs.get(i);
            if (r.getFieldName() != null) path.append(path.isEmpty() ? "" : ".").append(r.getFieldName());
            else path.append('[').append(r.getIndex()).append(']');
        }
        String at = path.isEmpty() ? "" : path + ": ";
        if (e instanceof UnrecognizedPropertyException u) {
            return at + "unknown field " + u.getPropertyName();
        }
        String message = e.getOriginalMessage();
        int cut = message.indexOf(" at [Source");
        return at + (cut > 0 ? message.substring(0, cut) : message);
    }
}
