package dev.rollout.stats;

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Always-valid inference for a difference in means: the mixture sequential probability ratio test (mSPRT) of Johari,
 * Koomen, Pekelis and Walsh ("Always Valid Inference: Continuous Monitoring of A/B Tests", Operations Research, 2022).
 *
 * <p>With the estimate d = mean_T − mean_C, its variance v = s_T²/n_T + s_C²/n_C, and a normal prior N(0, τ²) on the
 * true difference, the likelihood ratio against "no difference" is
 *
 * <pre>Λ = sqrt(v / (v + τ²)) · exp(τ² d² / (2 v (v + τ²)))</pre>
 *
 * Under no difference, Λ is (asymptotically) a nonnegative martingale, so by Ville's inequality the chance that it
 * <em>ever</em> exceeds 1/α is at most α. That is why 1/Λ is a p-value you may check after every new event: unlike
 * a fixed-sample z-test, repeated looks do not inflate false positives. The variances are estimated from the data,
 * so the guarantee is asymptotic (large samples), as in the paper.
 */
public final class Sequential {

    private Sequential() {}

    public static Comparison compare(Moments treatment, Moments control, double alpha, double tau2) {
        return compare(treatment, control, alpha, new double[] {tau2}, new double[] {1});
    }

    /**
     * The same test with a mixture of priors: N(0, τ²_k) with weight w_k, the weights summing to 1. Its likelihood
     * ratio is the weighted average of the single-prior ratios, still a nonnegative martingale with mean 1 when there is
     * no difference, so the guarantee above holds unchanged. A small τ² is most sensitive to a small difference, which
     * shows only after many samples; a large τ² to a large difference, which shows early. The price: a component of
     * weight w on its own must reach 1/(α·w) instead of 1/α.
     */
    public static Comparison compare(
            Moments treatment, Moments control, double alpha, double[] tau2, double[] weights) {
        if (tau2.length != weights.length || Math.abs(Arrays.stream(weights).sum() - 1) > 1e-9) {
            throw new IllegalArgumentException("one weight per τ², summing to 1");
        }
        if (treatment.n() < 2 || control.n() < 2) {
            return Comparison.notEnoughData(treatment.n(), control.n());
        }
        double d = treatment.mean() - control.mean();
        double v = treatment.variance() / treatment.n() + control.variance() / control.n();
        if (v == 0) {
            // Both arms constant: no noise, so any difference is certain and none is no evidence.
            return new Comparison(d, d, d, d == 0 ? 1 : 0, treatment.n(), control.n());
        }
        double p = Math.min(1, Math.exp(-logLambda(d, v, tau2, weights)));
        // The interval holds every difference δ the test would not reject. Λ depends on |d − δ| only and grows with
        // it, so the interval is d ± h with Λ(h) = 1/α. Below the smallest h at which one component alone reaches
        // 1/α, none does, so neither does their average; at the smallest h where one reaches 1/(α·w), the average
        // reaches 1/α. Bisect between the two (with one component they are equal: the closed form).
        double lo = Double.POSITIVE_INFINITY;
        double hi = Double.POSITIVE_INFINITY;
        for (int k = 0; k < tau2.length; k++) {
            lo = Math.min(lo, halfWidth(v, tau2[k], alpha));
            hi = Math.min(hi, halfWidth(v, tau2[k], alpha * weights[k]));
        }
        double target = Math.log(1 / alpha);
        while (hi - lo > 1e-12 * hi) {
            double mid = (lo + hi) / 2;
            if (logLambda(mid, v, tau2, weights) < target) lo = mid;
            else hi = mid;
        }
        return new Comparison(d, d - hi, d + hi, p, treatment.n(), control.n());
    }

    /** Where Λ for the single prior N(0, τ²) reaches 1/α, in closed form. */
    private static double halfWidth(double v, double tau2, double alpha) {
        return Math.sqrt(2 * v * (v + tau2) / tau2 * (Math.log(1 / alpha) + 0.5 * Math.log((v + tau2) / v)));
    }

    /** ln Λ at an estimated difference d of variance v: the log of the weighted average of the ratios. */
    private static double logLambda(double d, double v, double[] tau2, double[] weights) {
        double[] terms = new double[tau2.length];
        double max = Double.NEGATIVE_INFINITY;
        for (int k = 0; k < tau2.length; k++) {
            double t2 = tau2[k];
            terms[k] = Math.log(weights[k]) + 0.5 * Math.log(v / (v + t2)) + t2 * d * d / (2 * v * (v + t2));
            max = Math.max(max, terms[k]);
        }
        double sum = 0;
        for (double t : terms) sum += Math.exp(t - max);
        return max + Math.log(sum);
    }

    /**
     * The τ² that makes the interval narrowest when the estimate's variance reaches {@code plannedVariance}. The width
     * at variance v depends on r = τ²/v only through (1 + 1/r)(ln(1/α) + ½ ln(1 + r)), so the best τ² is a ratio that
     * depends on α alone, times the planned variance.
     */
    public static double tunedTau2(double alpha, double plannedVariance) {
        return BEST_RATIO.computeIfAbsent(alpha, Sequential::bestRatio) * plannedVariance;
    }

    private static final Map<Double, Double> BEST_RATIO = new ConcurrentHashMap<>();

    /** Golden-section search for the r minimising the width factor. */
    private static double bestRatio(double alpha) {
        double logAlpha = Math.log(1 / alpha);
        double lo = Math.log(1e-4);
        double hi = Math.log(1e4);
        double phi = (Math.sqrt(5) - 1) / 2;
        for (int i = 0; i < 80; i++) {
            double a = hi - phi * (hi - lo);
            double b = lo + phi * (hi - lo);
            if (widthFactor(Math.exp(a), logAlpha) < widthFactor(Math.exp(b), logAlpha)) hi = b;
            else lo = a;
        }
        return Math.exp((lo + hi) / 2);
    }

    private static double widthFactor(double r, double logAlpha) {
        return (1 + 1 / r) * (logAlpha + 0.5 * Math.log1p(r));
    }
}
