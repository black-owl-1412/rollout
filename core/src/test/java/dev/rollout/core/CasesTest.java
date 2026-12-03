package dev.rollout.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.rollout.core.Model.Clause;
import dev.rollout.core.Model.Flag;
import dev.rollout.core.Model.Rule;
import dev.rollout.core.Model.Segment;
import dev.rollout.core.Model.Serve;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** spec/cases.json: the evaluation rules, one case each, shared by every SDK. */
class CasesTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static JsonNode spec;
    private static Evaluator evaluator;

    @BeforeAll
    static void load() throws IOException {
        spec = JSON.readTree(Path.of("..", "spec", "cases.json").toFile());
        Map<String, Segment> segments = JSON.convertValue(spec.get("segments"), new TypeReference<>() {});
        evaluator = new Evaluator(segments);
    }

    private static Context context(JsonNode c) {
        Map<String, Object> attributes =
                c.has("attributes") ? JSON.convertValue(c.get("attributes"), new TypeReference<>() {}) : null;
        return new Context(c.get("key").asText(), attributes);
    }

    @Test
    void clauses() {
        assertThat(spec.get("clauses")).hasSizeGreaterThan(30);
        for (JsonNode c : spec.get("clauses")) {
            Clause clause = JSON.convertValue(c.get("clause"), Clause.class);
            Flag flag = new Flag(
                    "clause-test",
                    null,
                    true,
                    List.of(false, true),
                    0,
                    null,
                    List.of(new Rule("r", List.of(clause), Serve.variation(1))),
                    Serve.variation(0),
                    1);
            Evaluation e = evaluator.evaluate(flag, context(c.get("context")), "default");
            String name = c.get("name").asText();
            JsonNode expect = c.get("expect");
            if (expect.isTextual()) {
                assertThat(e.reason()).as(name).isEqualTo(Evaluation.Reason.ERROR);
            } else {
                assertThat(e.reason()).as(name).isNotEqualTo(Evaluation.Reason.ERROR);
                assertThat(e.variation() == 1).as(name).isEqualTo(expect.asBoolean());
            }
        }
    }

    @Test
    void flags() throws IOException {
        for (JsonNode c : spec.get("flags")) {
            Flag flag = JSON.treeToValue(c.get("flag"), Flag.class);
            Evaluation e = evaluator.evaluate(flag, context(c.get("context")), "default");
            JsonNode expect = c.get("expect");
            String name = c.get("name").asText();
            assertThat(e.reason().name())
                    .as(name)
                    .isEqualTo(expect.get("reason").asText());
            JsonNode value = JSON.valueToTree(e.value());
            assertThat(value).as(name).isEqualTo(expect.get("value"));
            assertThat(e.variation())
                    .as(name)
                    .isEqualTo(expect.has("variation") ? expect.get("variation").asInt() : null);
            assertThat(e.ruleId())
                    .as(name)
                    .isEqualTo(expect.has("ruleId") ? expect.get("ruleId").asText() : null);
        }
    }
}
