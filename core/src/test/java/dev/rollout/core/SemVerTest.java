package dev.rollout.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class SemVerTest {

    @Test
    void followsSemverPrecedence() {
        // semver.org example: 1.0.0-alpha < 1.0.0-alpha.1 < 1.0.0-alpha.beta < 1.0.0-beta < 1.0.0-beta.2
        // < 1.0.0-beta.11 < 1.0.0-rc.1 < 1.0.0
        List<String> ordered = List.of(
                "1.0.0-alpha",
                "1.0.0-alpha.1",
                "1.0.0-alpha.beta",
                "1.0.0-beta",
                "1.0.0-beta.2",
                "1.0.0-beta.11",
                "1.0.0-rc.1",
                "1.0.0",
                "1.0.1",
                "1.2.0",
                "2.10.0");
        for (int i = 0; i + 1 < ordered.size(); i++) {
            SemVer a = SemVer.parse(ordered.get(i));
            SemVer b = SemVer.parse(ordered.get(i + 1));
            assertThat(a.compareTo(b))
                    .as(ordered.get(i) + " < " + ordered.get(i + 1))
                    .isNegative();
            assertThat(b.compareTo(a)).isPositive();
        }
    }

    @Test
    void parsesShortFormsAndRejectsJunk() {
        assertThat(SemVer.parse("2").compareTo(SemVer.parse("2.0.0"))).isZero();
        assertThat(SemVer.parse("v1.2.3+build.5").compareTo(SemVer.parse("1.2.3")))
                .isZero();
        assertThat(SemVer.parse("1.2.x")).isNull();
        assertThat(SemVer.parse("01.2.3")).isNull();
        assertThat(SemVer.parse(123)).isNull();
    }
}
