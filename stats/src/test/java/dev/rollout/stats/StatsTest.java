package dev.rollout.stats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.Random;
import org.junit.jupiter.api.Test;

class StatsTest {

    @Test
    void momentsGiveMeanAndSampleVariance() {
        Moments m = Moments.of(2, 4, 4, 4, 5, 5, 7, 9);
        assertThat(m.mean()).isEqualTo(5);
        assertThat(m.variance()).isCloseTo(32.0 / 7, within(1e-12));
        assertThat(Moments.of(1, 2).plus(Moments.of(3))).isEqualTo(Moments.of(1, 2, 3));
    }

    @Test
    void fixedHorizonIsTheTextbookZTest() {
        // 120/1000 vs 100/1000: d = 0.02, se = sqrt(.12*.88/1000*1000/999 + .1*.9/1000*1000/999)
        Comparison c = FixedHorizon.compare(rate(1000, 120), rate(1000, 100), 0.05);
        double se = Math.sqrt((0.12 * 0.88 + 0.1 * 0.9) / 999);
        assertThat(c.difference()).isCloseTo(0.02, within(1e-12));
        assertThat(c.pValue()).isCloseTo(2 * (1 - Distributions.normalCdf(0.02 / se)), within(1e-12));
        assertThat(c.upper() - c.difference()).isCloseTo(1.959963984540054 * se, within(1e-9));
    }

    @Test
    void sequentialIntervalAndPValueAgree() {
        Random r = new Random(1);
        for (int i = 0; i < 200; i++) {
            long nT = 500 + r.nextInt(5000);
            long nC = 500 + r.nextInt(5000);
            Moments t = rate(nT, Math.round(nT * (0.05 + 0.05 * r.nextDouble())));
            Moments c = rate(nC, Math.round(nC * (0.05 + 0.05 * r.nextDouble())));
            Comparison s = Sequential.compare(t, c, 0.05, 1e-4);
            boolean excludesZero = s.lower() > 0 || s.upper() < 0;
            assertThat(excludesZero).isEqualTo(s.pValue() <= 0.05 + 1e-12);
        }
    }

    @Test
    void sequentialIsWiderThanFixedAtTheSameData() {
        Comparison fixed = FixedHorizon.compare(rate(5000, 600), rate(5000, 500), 0.05);
        Comparison seq = Sequential.compare(rate(5000, 600), rate(5000, 500), 0.05, 1e-4);
        assertThat(seq.upper() - seq.lower()).isGreaterThan(fixed.upper() - fixed.lower());
        assertThat(seq.pValue()).isGreaterThan(fixed.pValue());
    }

    @Test
    void tunedTau2MinimisesTheWidthAtThePlannedVariance() {
        double v = 4e-5;
        double tau2 = Sequential.tunedTau2(0.05, v);
        double best = halfWidth(v, tau2);
        for (double f : new double[] {0.3, 0.7, 1.5, 3}) {
            assertThat(halfWidth(v, tau2 * f)).isGreaterThan(best);
        }
    }

    @Test
    void mixtureIntervalEndsExactlyWhereThePValueReachesAlpha() {
        double[] tau2 = {1e-5, 4e-5, 1.6e-4};
        double[] weights = {0.5, 0.25, 0.25};
        Moments t = rate(2000, 130);
        Moments c = rate(20000, 1000);
        Comparison s = Sequential.compare(t, c, 0.05, tau2, weights);
        // Moving every treatment value down by the interval's lower end puts that end at zero: the test of "no
        // difference" is then exactly at its threshold.
        Comparison atTheEnd = Sequential.compare(shift(t, -s.lower()), c, 0.05, tau2, weights);
        assertThat(atTheEnd.pValue()).isCloseTo(0.05, within(1e-9));
    }

    @Test
    void mixtureIsNarrowEarlyAndCostsLittleAtThePlannedSize() {
        double planned = 2 * 0.05 * 0.95 / 5000;
        double single = Sequential.tunedTau2(0.05, planned);
        double[] tau2 = {single, 16 * single};
        double[] weights = {0.5, 0.5};
        // Early (100 per arm): the mixture's interval is much narrower. At the planned 5,000 per arm: a little wider.
        Moments early = rate(100, 5);
        assertThat(width(Sequential.compare(early, early, 0.05, tau2, weights)))
                .isLessThan(0.8 * width(Sequential.compare(early, early, 0.05, single)));
        Moments late = rate(5000, 250);
        assertThat(width(Sequential.compare(late, late, 0.05, tau2, weights)))
                .isBetween(
                        width(Sequential.compare(late, late, 0.05, single)),
                        1.08 * width(Sequential.compare(late, late, 0.05, single)));
    }

    private static double width(Comparison c) {
        return c.upper() - c.lower();
    }

    private static Moments shift(Moments m, double by) {
        return new Moments(m.n(), m.sum() + m.n() * by, m.sumSq() + 2 * by * m.sum() + m.n() * by * by);
    }

    private static double halfWidth(double v, double tau2) {
        return Math.sqrt(2 * v * (v + tau2) / tau2 * (Math.log(20) + 0.5 * Math.log((v + tau2) / v)));
    }

    @Test
    void srmFlagsABrokenSplit() {
        Srm.Result fine = Srm.check(new long[] {5100, 4900}, new double[] {5000, 5000});
        assertThat(fine.chiSquare()).isCloseTo(4, within(1e-12));
        assertThat(fine.pValue()).isCloseTo(0.0455002638963584, within(1e-12));
        assertThat(fine.mismatch()).isFalse();

        Srm.Result broken = Srm.check(new long[] {508_000, 492_000}, new double[] {1, 1});
        assertThat(broken.mismatch()).isTrue();

        Srm.Result ignoresZeroWeight = Srm.check(new long[] {900, 100, 7}, new double[] {9, 1, 0});
        assertThat(ignoresZeroWeight.degreesOfFreedom()).isEqualTo(1);
        assertThat(ignoresZeroWeight.chiSquare()).isZero();
    }

    /**
     * The point of the sequential test. Two identical variations (5 % conversion), checked after every 100 users per
     * arm, 100 times. A fixed-horizon test "finds" a difference in a large share of runs; the sequential one, with
     * one τ² or a mixture, stays under α.
     */
    @Test
    void peekingInflatesTheZTestButNotTheSequentialTest() {
        Random r = new Random(42);
        int runs = 1000;
        int zFalseAlarms = 0;
        int seqFalseAlarms = 0;
        int mixFalseAlarms = 0;
        double tau2 = Sequential.tunedTau2(0.05, 2 * 0.05 * 0.95 / 5000);
        double[] mixture = {tau2, 4 * tau2, 16 * tau2, 64 * tau2};
        double[] weights = {0.5, 1 / 6.0, 1 / 6.0, 1 / 6.0};
        for (int run = 0; run < runs; run++) {
            Moments t = Moments.EMPTY;
            Moments c = Moments.EMPTY;
            boolean z = false;
            boolean s = false;
            boolean m = false;
            for (int look = 0; look < 100; look++) {
                for (int i = 0; i < 100; i++) {
                    t = t.add(r.nextDouble() < 0.05 ? 1 : 0);
                    c = c.add(r.nextDouble() < 0.05 ? 1 : 0);
                }
                z |= FixedHorizon.compare(t, c, 0.05).pValue() < 0.05;
                s |= Sequential.compare(t, c, 0.05, tau2).pValue() < 0.05;
                m |= Sequential.compare(t, c, 0.05, mixture, weights).pValue() < 0.05;
            }
            zFalseAlarms += z ? 1 : 0;
            seqFalseAlarms += s ? 1 : 0;
            mixFalseAlarms += m ? 1 : 0;
        }
        assertThat(zFalseAlarms / (double) runs).isGreaterThan(0.2);
        assertThat(seqFalseAlarms / (double) runs).isLessThan(0.05);
        assertThat(mixFalseAlarms / (double) runs).isLessThan(0.05);
    }

    private static Moments rate(long n, long events) {
        return new Moments(n, events, events);
    }
}
