package dev.rollout.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FlagFilesTest {

    @TempDir
    Path dir;

    @Test
    void readsFlagsAndSegmentsFromEveryFile() throws Exception {
        write("checkout.yaml", """
                flags:
                  new-checkout:
                    variations: [false, true]
                    rules:
                      - id: nordics
                        clauses: [{ attribute: country, op: in, values: [NO, SE, DK] }]
                        serve: { variation: 1 }
                """);
        write("teams/segments.yml", """
                segments:
                  staff:
                    rules:
                      - clauses: [{ attribute: email, op: endsWith, values: ["@shop.example"] }]
                """);
        write("empty.yaml", "");
        FlagFiles.Desired files = FlagFiles.load(dir);
        assertThat(files.flags()).containsOnlyKeys("new-checkout");
        assertThat(files.segments()).containsOnlyKeys("staff");
        // In YAML 1.1 a bare NO is false. Norway must stay a country code.
        assertThat(files.flags()
                        .get("new-checkout")
                        .at("/rules/0/clauses/0/values/0")
                        .isTextual())
                .isTrue();
    }

    @Test
    void misspeltFieldsAreErrorsThatSayWhere() throws IOException {
        write("flags.yaml", """
                flags:
                  a:
                    variations: [false, true]
                    fallthru: { variation: 1 }
                  b:
                    variations: [false, true]
                    rules:
                      - id: r
                        clauses: [{ attr: country, op: in, values: [FR] }]
                        serve: { variation: 1 }
                  c:
                    variations: [false, true]
                    rules:
                      - id: r
                        clauses: [{ attribute: country, op: equals, values: [FR] }]
                        serve: { variation: 1 }
                """);
        List<String> problems = problems();
        assertThat(problems).hasSize(3);
        assertThat(problems.get(0)).isEqualTo("flags.yaml: flag a: unknown field fallthru");
        assertThat(problems.get(1)).isEqualTo("flags.yaml: flag b: rules[0].clauses[0]: unknown field attr");
        assertThat(problems.get(2))
                .startsWith("flags.yaml: flag c: rules[0].clauses[0].op: ")
                .contains("\"equals\"");
    }

    @Test
    void eachKeyIsDefinedOnceAndTheServerOwnsVersions() throws IOException {
        write("a.yaml", "flags:\n  x:\n    variations: [1]\n    version: 3\n");
        write("b.yaml", "flags:\n  y:\n    variations: [1]\n");
        write("c.yaml", "flags:\n  y:\n    variations: [2]\nsegment:\n  s: {}\n");
        write("d.yaml", "flags:\n  z:\n    variations: [1]\n  z:\n    variations: [2]\n");
        List<String> problems = problems();
        assertThat(problems).hasSize(4);
        assertThat(problems.get(0)).startsWith("a.yaml: flag x: key and version are not written in the files");
        assertThat(problems.get(1)).isEqualTo("c.yaml: flag y: also defined in b.yaml");
        assertThat(problems.get(2)).isEqualTo("c.yaml: unknown section segment (expected flags or segments)");
        assertThat(problems.get(3)).startsWith("d.yaml: Duplicate field 'z'");
    }

    private List<String> problems() throws IOException {
        return catchThrowableOfType(FlagFiles.Invalid.class, () -> FlagFiles.load(dir))
                .problems();
    }

    private void write(String name, String content) throws IOException {
        Path file = dir.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
