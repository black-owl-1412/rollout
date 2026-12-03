package dev.rollout.server.guard;

import dev.rollout.core.Model.Flag;
import dev.rollout.core.Model.WeightedVariation;
import dev.rollout.server.ApiException;
import dev.rollout.server.Settings;
import dev.rollout.server.store.Metrics;
import dev.rollout.server.store.Store;
import dev.rollout.stats.Comparison;
import dev.rollout.stats.Moments;
import dev.rollout.stats.Sequential;
import dev.rollout.stats.Srm;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.stereotype.Service;

/**
 * A/B results for a flag's current split: each metric per variation, each variation against the control with an
 * always-valid interval (fine to look at as often as you like), and the sample ratio check on exposures.
 */
@Service
public class Experiments {

    public static final double ALPHA = 0.05;

    public record VariationResult(int variation, long n, Double mean) {}

    /** Variation minus control. Null bounds: not enough data yet. */
    public record VersusControl(int variation, Double difference, Double lower, Double upper, double pValue) {}

    public record MetricResult(List<VariationResult> variations, List<VersusControl> versusControl) {}

    public record SrmResult(
            Map<Integer, Long> users, Map<Integer, Double> expectedShare, double pValue, boolean mismatch) {}

    public record Results(
            String flag,
            long sinceVersion,
            int control,
            double alpha,
            SrmResult srm,
            Map<String, MetricResult> metrics) {}

    private final Store store;
    private final Metrics metrics;
    private final int plannedSamples;

    public Experiments(Store store, Metrics metrics, Settings settings) {
        this.store = store;
        this.metrics = metrics;
        this.plannedSamples = settings.experimentPlannedSamples();
    }

    /** {@code control}: the variation others are compared with; by default the off variation. */
    public Results results(String key, Integer control) {
        Flag flag = store.flag(key).orElseThrow(() -> ApiException.notFound("no flag called " + key));
        int base = control != null ? control : flag.offVariation();
        if (base < 0 || base >= flag.variations().size()) {
            throw ApiException.badRequest("control must be a variation of " + key);
        }
        long since = store.splitSince(key);
        Map<String, Map<Integer, Moments>> sums = metrics.since(key, since);

        Map<String, MetricResult> out = new TreeMap<>();
        sums.forEach((metric, byVariation) -> {
            if (!metric.equals(Metrics.EXPOSURE)) out.put(metric, metric(byVariation, base));
        });
        return new Results(key, since, base, ALPHA, srm(flag, sums.getOrDefault(Metrics.EXPOSURE, Map.of())), out);
    }

    private MetricResult metric(Map<Integer, Moments> byVariation, int control) {
        List<VariationResult> variations = new ArrayList<>();
        new TreeMap<>(byVariation)
                .forEach((v, m) -> variations.add(new VariationResult(v, m.n(), m.n() == 0 ? null : m.mean())));
        Moments c = byVariation.getOrDefault(control, Moments.EMPTY);
        List<VersusControl> versus = new ArrayList<>();
        for (var e : new TreeMap<>(byVariation).entrySet()) {
            if (e.getKey() == control) continue;
            Comparison cmp = compare(e.getValue(), c);
            versus.add(new VersusControl(
                    e.getKey(), finite(cmp.difference()), finite(cmp.lower()), finite(cmp.upper()), cmp.pValue()));
        }
        return new MetricResult(variations, versus);
    }

    /** The sequential comparison, with τ² tuned for {@code plannedSamples} users in each arm. */
    private Comparison compare(Moments treatment, Moments control) {
        double pooled = treatment.plus(control).variance();
        double tau2 = pooled > 0 ? Sequential.tunedTau2(ALPHA, pooled * 2.0 / plannedSamples) : 1;
        return Sequential.compare(treatment, control, ALPHA, tau2);
    }

    /** Null when the fallthrough is not a split (nothing to check). */
    private static SrmResult srm(Flag flag, Map<Integer, Moments> exposures) {
        if (flag.fallthrough() == null || flag.fallthrough().rollout().isEmpty()) return null;
        List<WeightedVariation> split = flag.fallthrough().rollout();
        long[] observed = new long[split.size()];
        double[] weights = new double[split.size()];
        Map<Integer, Long> users = new LinkedHashMap<>();
        Map<Integer, Double> share = new LinkedHashMap<>();
        for (int i = 0; i < split.size(); i++) {
            WeightedVariation wv = split.get(i);
            observed[i] = exposures.getOrDefault(wv.variation(), Moments.EMPTY).n();
            weights[i] = wv.weight();
            users.put(wv.variation(), observed[i]);
            share.put(wv.variation(), wv.weight() / 10_000.0);
        }
        Srm.Result r = Srm.check(observed, weights);
        return new SrmResult(users, share, r.pValue(), r.mismatch());
    }

    private static Double finite(double v) {
        return Double.isFinite(v) ? v : null;
    }
}
