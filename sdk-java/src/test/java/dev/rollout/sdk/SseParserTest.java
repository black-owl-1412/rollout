package dev.rollout.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class SseParserTest {

    @Test
    void followsTheEventStreamFormat() {
        List<String> got = new ArrayList<>();
        SseParser p = new SseParser((event, data) -> got.add(event + "=" + data));
        for (String line : new String[] {
            ":heartbeat",
            "", // a comment alone is not an event
            "event:put",
            "data:{\"a\":1}",
            "",
            "event: patch",
            "data: line one",
            "data: line two",
            "",
            "data: no event name",
            "",
            "event: empty",
            "" // no data, no event
        }) {
            p.line(line);
        }
        assertThat(got).containsExactly("put={\"a\":1}", "patch=line one\nline two", "message=no event name");
    }
}
