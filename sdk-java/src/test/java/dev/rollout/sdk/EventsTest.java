package dev.rollout.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class EventsTest {

    /**
     * Two experiments, each with as many users as a flag remembers, all seen twice. Each user is one exposure per flag:
     * the users of one experiment do not push those of the other out of memory.
     */
    @Test
    void countsEachUserOncePerFlagAndSplit() {
        Events events = new Events();
        for (int round = 0; round < 2; round++) {
            for (int u = 0; u < Events.REMEMBERED_USERS; u++) {
                events.exposure("search", 1, u % 2, 11, "user-" + u);
                events.exposure("checkout", 1, u % 2, 22, "user-" + u);
            }
        }
        // A new split of one flag counts its users afresh.
        events.exposure("checkout", 2, 1, 23, "user-0");
        List<Events.Summary> sent = events.drain();
        assertThat(exposures(sent, "search", 1)).isEqualTo(Events.REMEMBERED_USERS);
        assertThat(exposures(sent, "checkout", 1)).isEqualTo(Events.REMEMBERED_USERS);
        assertThat(exposures(sent, "checkout", 2)).isEqualTo(1);
    }

    private static long exposures(List<Events.Summary> sent, String flag, long version) {
        return sent.stream()
                .filter(s -> s.flag().equals(flag)
                        && s.version() == version
                        && s.metric().equals(Events.EXPOSURE))
                .mapToLong(Events.Summary::n)
                .sum();
    }
}
