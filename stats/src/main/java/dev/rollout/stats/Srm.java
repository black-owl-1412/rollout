package dev.rollout.stats;

/**
 * Sample ratio mismatch: are users split between variations in the proportions the rollout asked for? A split that
 * is off (say 50.8 / 49.2 over a million users) means assignment or logging is broken, and the experiment's results
 * cannot be trusted whatever they say. Chi-square goodness-of-fit test; the usual alarm threshold is p < 0.001.
 */
public final class Srm {

    public static final double THRESHOLD = 0.001;

    private Srm() {}

    public record Result(double chiSquare, int degreesOfFreedom, double pValue) {
        public boolean mismatch() {
            return pValue < THRESHOLD;
        }
    }

    /** {@code weights} need not sum to anything in particular; variations with weight 0 are ignored. */
    public static Result check(long[] observed, double[] weights) {
        if (observed.length != weights.length) {
            throw new IllegalArgumentException("one weight per variation");
        }
        long total = 0;
        double weightSum = 0;
        int used = 0;
        for (int i = 0; i < observed.length; i++) {
            if (weights[i] > 0) {
                total += observed[i];
                weightSum += weights[i];
                used++;
            }
        }
        if (used < 2 || total == 0) {
            return new Result(0, Math.max(0, used - 1), 1);
        }
        double chi2 = 0;
        for (int i = 0; i < observed.length; i++) {
            if (weights[i] > 0) {
                double expected = total * weights[i] / weightSum;
                chi2 += Math.pow(observed[i] - expected, 2) / expected;
            }
        }
        return new Result(chi2, used - 1, Distributions.chiSquareSurvival(chi2, used - 1));
    }
}
