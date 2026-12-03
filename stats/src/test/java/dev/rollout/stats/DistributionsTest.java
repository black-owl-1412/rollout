package dev.rollout.stats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.Test;

class DistributionsTest {

    @Test
    void normalCdfMatchesTables() {
        assertThat(Distributions.normalCdf(0)).isCloseTo(0.5, within(1e-15));
        assertThat(Distributions.normalCdf(1.96)).isCloseTo(0.9750021048517795, within(1e-13));
        assertThat(Distributions.normalCdf(-3)).isCloseTo(0.0013498980316301, within(1e-15));
        assertThat(Distributions.normalCdf(-10)).isCloseTo(7.619853024160527e-24, within(1e-35));
    }

    @Test
    void normalQuantileInvertsTheCdf() {
        assertThat(Distributions.normalQuantile(0.975)).isCloseTo(1.959963984540054, within(1e-12));
        assertThat(Distributions.normalQuantile(0.5)).isCloseTo(0, within(1e-12));
        assertThat(Distributions.normalQuantile(0.001)).isCloseTo(-3.090232306167813, within(1e-12));
    }

    @Test
    void chiSquareMatchesTables() {
        assertThat(Distributions.chiSquareSurvival(3.841458820694124, 1)).isCloseTo(0.05, within(1e-12));
        // With 2 degrees of freedom the survival function is exactly exp(-x/2).
        assertThat(Distributions.chiSquareSurvival(7.3, 2)).isCloseTo(Math.exp(-3.65), within(1e-15));
        assertThat(Distributions.chiSquareSurvival(27.877164871256568, 9)).isCloseTo(0.001, within(1e-12));
    }

    @Test
    void logGamma() {
        assertThat(Distributions.logGamma(0.5)).isCloseTo(0.5723649429247001, within(1e-14));
        assertThat(Distributions.logGamma(10)).isCloseTo(Math.log(362880), within(1e-12));
    }
}
