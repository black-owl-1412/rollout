package dev.rollout.stats;

/**
 * Treatment minus control for one metric: the estimate, a confidence interval and a p-value. For the sequential
 * version these stay valid however often they are looked at.
 */
public record Comparison(double difference, double lower, double upper, double pValue, long nTreatment, long nControl) {

    public boolean enoughData() {
        return !Double.isNaN(difference);
    }

    static Comparison notEnoughData(long nT, long nC) {
        return new Comparison(Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, 1, nT, nC);
    }
}
