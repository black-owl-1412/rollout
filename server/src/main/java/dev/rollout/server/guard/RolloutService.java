package dev.rollout.server.guard;

import dev.rollout.core.Bucketing;
import dev.rollout.core.Model.Flag;
import dev.rollout.core.Model.Serve;
import dev.rollout.core.Model.WeightedVariation;
import dev.rollout.guard.Decision;
import dev.rollout.guard.GuardPolicy;
import dev.rollout.guard.GuardPolicy.Observation;
import dev.rollout.guard.Plan;
import dev.rollout.server.ApiException;
import dev.rollout.server.guard.RolloutState.Evidence;
import dev.rollout.server.guard.RolloutState.Status;
import dev.rollout.server.store.Metrics;
import dev.rollout.server.store.Rollouts;
import dev.rollout.server.store.Store;
import dev.rollout.stats.Comparison;
import dev.rollout.stats.Moments;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Runs guarded rollouts. Starting one puts the first stage's share of users on the new variation. Then, every few
 * seconds, {@link #check} reads the metrics reported since the stage began and applies {@link GuardPolicy}'s
 * decision: roll back, advance, finish, or wait. Every change to the flag goes through the store, so it is audited
 * and streamed to SDKs like a change made by a person, with the actor "guard".
 */
@Service
public class RolloutService {

    public static final String ACTOR = "guard";

    private final Store store;
    private final Rollouts rollouts;
    private final Metrics metrics;
    private final Clock clock;

    public RolloutService(Store store, Rollouts rollouts, Metrics metrics, Clock clock) {
        this.store = store;
        this.rollouts = rollouts;
        this.metrics = metrics;
        this.clock = clock;
    }

    @Transactional
    public RolloutState start(String key, RolloutSpec spec, String actor) {
        // Lock order everywhere: the rollout row, then the flag row.
        if (rollouts.lock(key).filter(r -> r.status() == Status.RUNNING).isPresent()) {
            throw ApiException.conflict("flag " + key + " already has a guarded rollout running");
        }
        Flag flag = store.lockLiveFlag(key);
        int n = flag.variations().size();
        if (spec.from() < 0 || spec.from() >= n || spec.to() < 0 || spec.to() >= n) {
            throw ApiException.invalid(List.of("from and to must be variations of " + key + " (0 to " + (n - 1) + ")"));
        }
        if (!flag.on()) {
            throw ApiException.conflict("turn " + key + " on first: while it is off, nobody gets the fallthrough");
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        store.setFallthrough(key, split(spec, 0, bucketBy(flag)), actor, "guarded rollout started: " + describe(spec));
        RolloutState state = new RolloutState(
                key, spec, Status.RUNNING, 0, now, now, null, "started stage 1 (" + percent(spec, 0) + ")", Map.of());
        rollouts.save(state);
        return state;
    }

    @Transactional
    public RolloutState abort(String key, String actor) {
        RolloutState r = rollouts.lock(key)
                .filter(s -> s.status() == Status.RUNNING)
                .orElseThrow(() -> ApiException.conflict("flag " + key + " has no guarded rollout running"));
        String decision = "aborted by " + actor + " at stage " + (r.stage() + 1) + "; everyone back on variation "
                + r.spec().from();
        store.setFallthrough(key, Serve.variation(r.spec().from()), actor, decision);
        RolloutState done = r.finished(Status.ABORTED, OffsetDateTime.now(clock), decision, r.evidence());
        rollouts.save(done);
        return done;
    }

    /** One check of one rollout. Does nothing if it is not running or another server instance is checking it. */
    @Transactional
    public void check(String key) {
        RolloutState r = rollouts.lockRunning(key).orElse(null);
        if (r == null) return;
        RolloutSpec spec = r.spec();
        Plan plan = spec.plan();
        Map<String, Observation> data = observations(key, spec);
        OffsetDateTime now = OffsetDateTime.now(clock);
        Decision decision = GuardPolicy.decide(plan, r.stage(), Duration.between(r.stageStartedAt(), now), data);
        Map<String, Evidence> evidence = RolloutState.evidence(GuardPolicy.evidence(plan, r.stage(), data));
        switch (decision) {
            case Decision.Wait w -> rollouts.save(r.waiting(w.why(), evidence));
            case Decision.Advance a -> {
                String why = "stage " + (r.stage() + 1) + " passed; stage " + (a.nextStage() + 1) + ": "
                        + percent(spec, a.nextStage()) + " on variation " + spec.to();
                store.setFallthrough(key, split(spec, a.nextStage(), bucketBy(store.lockLiveFlag(key))), ACTOR, why);
                rollouts.save(r.next(a.nextStage(), now, why, evidence));
            }
            case Decision.Complete c -> {
                String why = "all " + plan.stages().size() + " stages passed; everyone on variation " + spec.to();
                store.setFallthrough(key, Serve.variation(spec.to()), ACTOR, why);
                rollouts.save(r.finished(Status.COMPLETED, now, why, evidence));
            }
            case Decision.Rollback b -> {
                String why = "rolled back at stage " + (r.stage() + 1) + ": " + b.metric() + " is worse on variation "
                        + spec.to() + " " + describe(b.evidence()) + "; everyone back on variation " + spec.from();
                store.setFallthrough(key, Serve.variation(spec.from()), ACTOR, why);
                rollouts.save(r.finished(Status.ROLLED_BACK, now, why, evidence));
            }
        }
    }

    /** The stage's data: for each guard metric, the new and the old variation, since the stage's split began. */
    private Map<String, Observation> observations(String key, RolloutSpec spec) {
        Map<String, Map<Integer, Moments>> sums = metrics.since(key, store.splitSince(key));
        Map<String, Observation> out = new HashMap<>();
        for (Plan.Guard g : spec.guards()) {
            Map<Integer, Moments> byVariation = sums.getOrDefault(g.metric(), Map.of());
            out.put(
                    g.metric(),
                    new Observation(
                            byVariation.getOrDefault(spec.to(), Moments.EMPTY),
                            byVariation.getOrDefault(spec.from(), Moments.EMPTY)));
        }
        return out;
    }

    private static Serve split(RolloutSpec spec, int stage, String bucketBy) {
        int weight = spec.stages().get(stage).weight();
        return new Serve(
                null,
                List.of(
                        new WeightedVariation(spec.to(), weight),
                        new WeightedVariation(spec.from(), Bucketing.BUCKETS - weight)),
                bucketBy);
    }

    private static String bucketBy(Flag flag) {
        return flag.fallthrough() == null ? "key" : flag.fallthrough().bucketBy();
    }

    private static String percent(RolloutSpec spec, int stage) {
        return String.format(Locale.ROOT, "%.4g %%", spec.stages().get(stage).weight() / 100.0)
                .replaceFirst("\\.?0+ %", " %");
    }

    private static String describe(RolloutSpec spec) {
        StringBuilder s = new StringBuilder("variation " + spec.from() + " to " + spec.to() + " in stages of ");
        for (int i = 0; i < spec.stages().size(); i++)
            s.append(i == 0 ? "" : ", ").append(percent(spec, i));
        s.append(", guarded by ");
        for (int i = 0; i < spec.guards().size(); i++) {
            Plan.Guard g = spec.guards().get(i);
            s.append(i == 0 ? "" : ", ")
                    .append(g.metric())
                    .append(g.higherIsWorse() ? " (lower is better)" : " (higher is better)");
        }
        return s.toString();
    }

    private static String describe(Comparison c) {
        return String.format(
                Locale.ROOT,
                "by %+.4g (always-valid interval %+.4g to %+.4g; %d samples on the new variation, %d on the old)",
                c.difference(),
                c.lower(),
                c.upper(),
                c.nTreatment(),
                c.nControl());
    }
}
