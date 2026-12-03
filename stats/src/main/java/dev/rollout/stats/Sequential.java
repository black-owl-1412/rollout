package dev.rollout.stats;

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
        if (treatment.n() < 2 || control.n() < 2) {
            return Comparison.notEnoughData(treatment.n(), control.n());
        }
        double d = treatment.mean() - control.mean();
        double v = treatment.variance() / treatment.n() + control.variance() / control.n();
        if (v == 0) {
            // Both arms constant: no noise, so any difference is certain and none is no evidence.
            return new Comparison(d, d, d, d == 0 ? 1 : 0, treatment.n(), control.n());
        }
        double logLambda = 0.5 * Math.log(v / (v + tau2)) + tau2 * d * d / (2 * v * (v + tau2));
        double p = Math.min(1, Math.exp(-logLambda));
        double half = Math.sqrt(2 * v * (v + tau2) / tau2 * (Math.log(1 / alpha) + 0.5 * Math.log((v + tau2) / v)));
        return new Comparison(d, d - half, d + half, p, treatment.n(), control.n());
    }

    /**
     * The τ² that makes the interval narrowest when the estimate's variance reaches {@code plannedVariance}. The width
     * at variance v depends on r = τ²/v only through (1 + 1/r)(ln(1/α) + ½ ln(1 + r)); this minimises that over r.
     */
    public static double tunedTau2(double alpha, double plannedVariance) {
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
        return Math.exp((lo + hi) / 2) * plannedVariance;
    }

    private static double widthFactor(double r, double logAlpha) {
        return (1 + 1 / r) * (logAlpha + 0.5 * Math.log1p(r));
    }
}
