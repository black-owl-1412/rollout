package dev.rollout.stats;

/**
 * Sufficient statistics of a metric for one variation: count, sum and sum of squares. Enough for means and variances,
 * and they add, so SDKs can pre-aggregate and the server never stores raw events. A rate metric (error or not) is
 * the special case where every value is 0 or 1.
 */
public record Moments(long n, double sum, double sumSq) {

    public static final Moments EMPTY = new Moments(0, 0, 0);

    public static Moments of(double... values) {
        Moments m = EMPTY;
        for (double v : values) m = m.add(v);
        return m;
    }

    public Moments add(double value) {
        return new Moments(n + 1, sum + value, sumSq + value * value);
    }

    public Moments plus(Moments other) {
        return new Moments(n + other.n, sum + other.sum, sumSq + other.sumSq);
    }

    public double mean() {
        return n == 0 ? Double.NaN : sum / n;
    }

    /** Sample variance (n − 1 in the denominator), clamped at 0 against rounding. */
    public double variance() {
        return n < 2 ? Double.NaN : Math.max(0, (sumSq - sum * sum / n) / (n - 1));
    }
}
