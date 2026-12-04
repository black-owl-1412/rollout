package dev.rollout.bench;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.rollout.core.Context;
import dev.rollout.core.Evaluation;
import dev.rollout.core.Evaluator;
import dev.rollout.core.Model.Clause;
import dev.rollout.core.Model.Flag;
import dev.rollout.core.Model.Op;
import dev.rollout.core.Model.Rule;
import dev.rollout.core.Model.Segment;
import dev.rollout.core.Model.SegmentRule;
import dev.rollout.core.Model.Serve;
import dev.rollout.core.Model.WeightedVariation;
import dev.rollout.sdk.RolloutClient;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.IntStream;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

/**
 * How long a flag check takes in the application: the evaluator alone on three kinds of flag, and the Java SDK's
 * {@code evaluate}, which also records the exposure of users in a percentage split. Each call uses the next of 4,096
 * users, with different attributes, so no result can be cached.
 *
 * <pre>java -jar bench/target/benchmarks.jar EvaluationBenchmark</pre>
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(2)
public class EvaluationBenchmark {

    private static final int USERS = 4096;
    private static final List<Object> BOOLEANS = List.of(false, true);
    private static final Serve TEN_PERCENT =
            Serve.rollout(List.of(new WeightedVariation(0, 9_000), new WeightedVariation(1, 1_000)));

    /** On, with one variation for everyone: the cheapest flag there is. */
    private final Flag simple = new Flag("simple", null, true, BOOLEANS, 0, null, null, Serve.variation(1), 1);

    /** 10 % of users, chosen by the hash of their key. */
    private final Flag split = new Flag("split", null, true, BOOLEANS, 0, null, null, TEN_PERCENT, 1);

    /**
     * Four rules that most users go through without a match (a country and plan, an email domain, an app version, a
     * segment with its own rule), then the 10 % split.
     */
    private final Flag targeted = new Flag(
            "targeted",
            null,
            true,
            BOOLEANS,
            0,
            null,
            List.of(
                    new Rule(
                            "eu-enterprise",
                            List.of(
                                    clause("country", Op.in, "FR", "DE", "ES", "IT", "NL"),
                                    clause("plan", Op.in, "enterprise")),
                            Serve.variation(1)),
                    new Rule("staff", List.of(clause("email", Op.endsWith, "@rollout.dev")), Serve.variation(1)),
                    new Rule("old-apps", List.of(clause("appVersion", Op.semVerLessThan, "2.0.0")), Serve.variation(0)),
                    new Rule("beta", List.of(clause(null, Op.segmentMatch, "beta")), Serve.variation(1))),
            TEN_PERCENT,
            1);

    private final Segment beta = new Segment(
            "beta",
            IntStream.range(0, 100).mapToObj(i -> "tester-" + i).toList(),
            List.of(),
            List.of(new SegmentRule(List.of(clause("plan", Op.in, "beta-program")))),
            1);

    private final Evaluator evaluator = new Evaluator(Map.of("beta", beta));
    private final Context[] users = new Context[USERS];
    private int next;

    private RolloutClient client;
    private Path cache;
    // Kept so the setting is not garbage collected: the SDK logs that it cannot reach the (absent) server.
    private final Logger sdkLog = Logger.getLogger(RolloutClient.class.getName());

    @Setup
    public void setUp() throws IOException {
        String[] countries = {"FR", "US", "BR", "JP", "DE", "IN", "GB", "MA"};
        String[] plans = {"free", "free", "free", "pro", "pro", "enterprise"};
        for (int i = 0; i < USERS; i++) {
            users[i] = new Context(
                    "user-" + i,
                    Map.of(
                            "country",
                            countries[i % countries.length],
                            "plan",
                            plans[i % plans.length],
                            "email",
                            "user-" + i + "@example.com",
                            "appVersion",
                            "2." + (i % 7) + "." + (i % 3)));
        }
        // The SDK starts from a cache file and evaluates locally; the server it is pointed at does not exist.
        sdkLog.setLevel(Level.OFF);
        cache = Files.createTempFile("rollout-bench", ".json");
        new ObjectMapper()
                .writeValue(
                        cache.toFile(),
                        Map.of(
                                "flags",
                                Map.of("split", split, "targeted", targeted),
                                "segments",
                                Map.of("beta", beta)));
        client = RolloutClient.builder("http://127.0.0.1:9", "sdk-key-for-the-benchmark")
                .cacheFile(cache)
                .startWait(Duration.ZERO)
                .build();
        if (client.version("split") != 1) throw new IllegalStateException("the SDK did not load the cache file");
    }

    @TearDown
    public void tearDown() throws IOException {
        client.close();
        Files.deleteIfExists(cache);
    }

    private Context user() {
        return users[next++ & (USERS - 1)];
    }

    @Benchmark
    public Evaluation simpleFlag() {
        return evaluator.evaluate(simple, user(), false);
    }

    @Benchmark
    public Evaluation percentageSplit() {
        return evaluator.evaluate(split, user(), false);
    }

    @Benchmark
    public Evaluation fourRulesThenSplit() {
        return evaluator.evaluate(targeted, user(), false);
    }

    /** The application's call: flag lookup, evaluation, and the exposure record (a set lookup under a lock). */
    @Benchmark
    public Evaluation sdkEvaluate() {
        return client.evaluate("split", user(), false);
    }

    private static Clause clause(String attribute, Op op, Object... values) {
        return new Clause(attribute, op, List.of(values), false);
    }
}
