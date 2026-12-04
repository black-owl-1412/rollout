package dev.rollout.bench;

import dev.rollout.core.Bucketing;
import dev.rollout.guard.Decision;
import dev.rollout.guard.GuardPolicy;
import dev.rollout.guard.GuardPolicy.Observation;
import dev.rollout.guard.Plan;
import dev.rollout.stats.Comparison;
import dev.rollout.stats.FixedHorizon;
import dev.rollout.stats.Moments;
import dev.rollout.stats.Sequential;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * How many users see a bad release with and without the guard, and how often a sound release is rolled back by
 * mistake.
 *
 * <p>One run: 100,000 users make 2,000,000 requests, each from a user picked at random. The flag's real bucketing
 * decides who is on the new version, and the real {@link GuardPolicy} is consulted every 1,000 requests, as the
 * server's controller is every few seconds. A request fails with the old version's error rate (1 %) or the new
 * one's. Run {@code i} uses seed {@code i} in every row, so the rows differ only in what they vary.
 *
 * <pre>java -cp bench/target/benchmarks.jar dev.rollout.bench.RolloutSimulation</pre>
 */
public final class RolloutSimulation {

    static final int USERS = 100_000;
    static final long REQUESTS = 2_000_000;
    static final int CHECK_EVERY = 1_000;
    static final double OLD_ERROR_RATE = 0.01;
    private static final String[] KEYS =
            IntStream.range(0, USERS).mapToObj(u -> "user-" + u).toArray(String[]::new);

    /** 1 %, 5 %, 25 %, 50 %, then everyone; each stage needs 5,000 requests on the new version. */
    static final Plan PLAN = new Plan(
            List.of(
                    new Plan.Stage(100, Duration.ZERO, 5_000),
                    new Plan.Stage(500, Duration.ZERO, 5_000),
                    new Plan.Stage(2_500, Duration.ZERO, 5_000),
                    new Plan.Stage(5_000, Duration.ZERO, 5_000)),
            List.of(new Plan.Guard("error", true, 0)),
            0.05);

    enum Guard {
        /** This project's guard: {@link GuardPolicy}, a sequential test with a mixture of τ². */
        SEQUENTIAL,
        /** The guard as first built: the sequential test with one τ², tuned for the stage's minimum sample size. */
        ONE_TAU2,
        /**
         * The textbook z-test in place of the sequential one, at the same significance level and checked as often:
         * the mistake the sequential test exists to avoid.
         */
        Z_TEST,
        /** The same stages on the same schedule, never rolled back. */
        NONE
    }

    /** {@code stoppedAtStage}: the stage (0-based) the release was rolled back at, or -1. */
    record Run(int stoppedAtStage, int exposedUsers) {
        boolean rolledBack() {
            return stoppedAtStage >= 0;
        }
    }

    static Run run(Guard guard, double newErrorRate, long seed) {
        SplittableRandom random = new SplittableRandom(seed);
        String salt = "sim-" + seed; // each run sends a different 1 % of users first
        int[] bucket = new int[USERS];
        for (int u = 0; u < USERS; u++) bucket[u] = Bucketing.bucket("checkout", salt, KEYS[u]);
        boolean[] exposed = new boolean[USERS];
        int exposedUsers = 0;
        int stage = 0;
        boolean everyone = false;
        long nNew = 0, errorsNew = 0, nOld = 0, errorsOld = 0;
        for (long r = 1; r <= REQUESTS; r++) {
            int user = random.nextInt(USERS);
            boolean onNew = everyone || bucket[user] < PLAN.stages().get(stage).weight();
            boolean failed = random.nextDouble() < (onNew ? newErrorRate : OLD_ERROR_RATE);
            if (onNew) {
                if (!exposed[user]) {
                    exposed[user] = true;
                    exposedUsers++;
                }
                nNew++;
                if (failed) errorsNew++;
            } else {
                nOld++;
                if (failed) errorsOld++;
            }
            if (everyone || r % CHECK_EVERY != 0) continue;
            // An error is a 0/1 value per request: n, sum and sum of squares (equal for 0/1 values).
            Observation o =
                    new Observation(new Moments(nNew, errorsNew, errorsNew), new Moments(nOld, errorsOld, errorsOld));
            Decision d = decide(guard, stage, o);
            if (d instanceof Decision.Rollback) {
                return new Run(stage, exposedUsers);
            } else if (d instanceof Decision.Advance a) {
                stage = a.nextStage();
                nNew = errorsNew = nOld = errorsOld = 0; // as on the server: each split's data starts afresh
            } else if (d instanceof Decision.Complete) {
                everyone = true;
            }
        }
        return new Run(-1, exposedUsers);
    }

    /** The variations swap the test and keep the rest of the policy: minimum samples per stage, then advance. */
    private static Decision decide(Guard guard, int stage, Observation o) {
        if (guard == Guard.SEQUENTIAL) {
            return GuardPolicy.decide(PLAN, stage, Duration.ZERO, Map.of("error", o));
        }
        double alpha = PLAN.alphaPerTest();
        Comparison c = switch (guard) {
            case ONE_TAU2 -> oneTau2(o, PLAN.stages().get(stage), alpha);
            case Z_TEST -> FixedHorizon.compare(o.treatment(), o.control(), alpha);
            default -> null;
        };
        if (c != null && c.lower() > PLAN.guards().getFirst().tolerance()) {
            return new Decision.Rollback("error", c);
        }
        return ignoringHarm(stage, o);
    }

    /** GuardPolicy's comparison before it used a mixture. */
    private static Comparison oneTau2(Observation o, Plan.Stage stage, double alpha) {
        double pooledVariance = o.treatment().plus(o.control()).variance();
        if (!(pooledVariance > 0)) {
            return Sequential.compare(o.treatment(), o.control(), alpha, 1);
        }
        double share = stage.weight() / 10_000.0;
        double plannedControl = stage.minSamples() * (1 - share) / share;
        double plannedVariance = pooledVariance * (1.0 / stage.minSamples() + 1 / plannedControl);
        return Sequential.compare(o.treatment(), o.control(), alpha, Sequential.tunedTau2(alpha, plannedVariance));
    }

    /** What the policy decides when no metric counts as harmful. */
    private static Decision ignoringHarm(int stage, Observation o) {
        if (o.treatment().n() < PLAN.stages().get(stage).minSamples()) return new Decision.Wait("");
        return stage + 1 < PLAN.stages().size() ? new Decision.Advance(stage + 1) : new Decision.Complete();
    }

    /** {@code stoppedAt[s]}: how many runs were rolled back at stage s. */
    record Summary(int runs, int rolledBack, int[] stoppedAt, int medianExposed, int p95Exposed) {
        double rolledBackShare() {
            return rolledBack / (double) runs;
        }
    }

    static Summary summarize(Guard guard, double newErrorRate, int runs) {
        List<Run> results = IntStream.range(0, runs)
                .parallel()
                .mapToObj(i -> run(guard, newErrorRate, i))
                .toList();
        int[] stoppedAt = new int[PLAN.stages().size()];
        results.stream().filter(Run::rolledBack).forEach(r -> stoppedAt[r.stoppedAtStage()]++);
        int[] exposed = results.stream().mapToInt(Run::exposedUsers).sorted().toArray();
        return new Summary(
                runs,
                Arrays.stream(stoppedAt).sum(),
                stoppedAt,
                exposed[runs / 2],
                exposed[(int) Math.ceil(runs * 0.95) - 1]);
    }

    public static void main(String[] args) {
        int runs = args.length > 0 ? Integer.parseInt(args[0]) : 200;
        int soundRuns = args.length > 1 ? Integer.parseInt(args[1]) : 1_000;
        System.out.printf(
                Locale.ROOT,
                "%,d users, %,d requests per run. The old version fails %s of requests. Stages %s, %,d requests"
                        + " on the new version each, checked every %,d requests, α = %s.%n%n",
                USERS,
                REQUESTS,
                pct(OLD_ERROR_RATE),
                PLAN.stages().stream().map(s -> pct(s.weight() / 10_000.0)).collect(Collectors.joining(", ")),
                PLAN.stages().getFirst().minSamples(),
                CHECK_EVERY,
                PLAN.alpha());

        System.out.printf(Locale.ROOT, "Bad releases, %d runs each. Users who saw the new version:%n%n", runs);
        System.out.println("| New version fails | Rolled back | at stage 1 % / 5 % / 25 % / 50 % | With the guard"
                + " (median, 95th pct) | Guard with one τ² | z-test checked as often | No guard |");
        System.out.println("|---|---|---|---|---|---|---|");
        for (double rate : new double[] {0.0125, 0.015, 0.02, 0.03, 0.05, 0.10}) {
            Summary s = summarize(Guard.SEQUENTIAL, rate, runs);
            System.out.printf(
                    Locale.ROOT,
                    "| %s | %s | %s | %s | %s | %s | %s |%n",
                    pct(rate),
                    pct(s.rolledBackShare()),
                    stages(s),
                    exposed(s),
                    exposed(summarize(Guard.ONE_TAU2, rate, runs)),
                    exposed(summarize(Guard.Z_TEST, rate, runs)),
                    exposed(summarize(Guard.NONE, rate, runs)));
        }

        System.out.printf(
                Locale.ROOT,
                "%nA sound release (it fails %s of requests, like the old one), %,d runs:%n%n",
                pct(OLD_ERROR_RATE),
                soundRuns);
        System.out.println("| Guard | Rolled back by mistake | at stage 1 % / 5 % / 25 % / 50 % |");
        System.out.println("|---|---|---|");
        for (Guard guard : List.of(Guard.SEQUENTIAL, Guard.ONE_TAU2, Guard.Z_TEST)) {
            Summary s = summarize(guard, OLD_ERROR_RATE, soundRuns);
            String name = switch (guard) {
                case SEQUENTIAL -> "the guard";
                case ONE_TAU2 -> "guard with one τ²";
                default -> "z-test checked as often";
            };
            System.out.printf(
                    Locale.ROOT, "| %s | %,d (%s) | %s |%n", name, s.rolledBack(), pct(s.rolledBackShare()), stages(s));
        }
    }

    private static String exposed(Summary s) {
        return String.format(Locale.ROOT, "%,d, %,d", s.medianExposed(), s.p95Exposed());
    }

    private static String stages(Summary s) {
        return Arrays.stream(s.stoppedAt()).mapToObj(String::valueOf).collect(Collectors.joining(" / "));
    }

    private static String pct(double share) {
        return new java.math.BigDecimal(share * 100)
                        .round(new java.math.MathContext(3))
                        .stripTrailingZeros()
                        .toPlainString()
                + " %";
    }
}
