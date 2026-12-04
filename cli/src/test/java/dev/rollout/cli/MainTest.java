package dev.rollout.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The exit status is what CI acts on. */
class MainTest {

    @TempDir
    Path dir;

    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private int run(Map<String, String> env, String... args) {
        return Main.run(args, env, new PrintStream(new ByteArrayOutputStream()), new PrintStream(err));
    }

    @Test
    void wrongArgumentsAre2() {
        assertThat(run(Map.of(), "deploy", dir.toString())).isEqualTo(2);
        assertThat(run(Map.of(), "plan")).isEqualTo(2);
        assertThat(run(Map.of(), "plan", dir.toString(), "--actor")).isEqualTo(2);
        assertThat(err.toString()).contains(Main.USAGE);
        assertThat(run(Map.of(), "plan", dir.toString())).isEqualTo(2);
        assertThat(err.toString()).contains("set ROLLOUT_ADMIN_TOKEN");
    }

    @Test
    void invalidFilesAre1BeforeAnythingIsSent() throws Exception {
        Files.writeString(dir.resolve("flags.yaml"), "flags:\n  x:\n    fallthru: {}\n");
        // Nothing listens on this port: the files are checked before the server is contacted.
        Map<String, String> env = Map.of("ROLLOUT_ADMIN_TOKEN", "t", "ROLLOUT_URL", "http://127.0.0.1:9");
        assertThat(run(env, "apply", dir.toString())).isEqualTo(1);
        assertThat(err.toString()).contains("flags.yaml: flag x: unknown field fallthru");
    }
}
