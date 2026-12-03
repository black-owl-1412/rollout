package dev.rollout.stats;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The textbook two-sample z-test. Valid when you look once, at a sample size fixed in advance. Kept to show, in the
 * simulations, what goes wrong when a dashboard or a rollout controller checks it repeatedly.
 */
public final class FixedHorizon {

    private static final Map<Double, Double> CRITICAL = new ConcurrentHashMap<>();

    private FixedHorizon() {}

    public static Comparison compare(Moments treatment, Moments control, double alpha) {
        if (treatment.n() < 2 || control.n() < 2) {
            return Comparison.notEnoughData(treatment.n(), control.n());
        }
        double d = treatment.mean() - control.mean();
        double se = Math.sqrt(treatment.variance() / treatment.n() + control.variance() / control.n());
        if (se == 0) {
            return new Comparison(d, d, d, d == 0 ? 1 : 0, treatment.n(), control.n());
        }
        double z = CRITICAL.computeIfAbsent(alpha, a -> Distributions.normalQuantile(1 - a / 2));
        double p = 2 * (1 - Distributions.normalCdf(Math.abs(d) / se));
        return new Comparison(d, d - z * se, d + z * se, p, treatment.n(), control.n());
    }
}
