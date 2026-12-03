package dev.rollout.server.store;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.rollout.server.guard.RolloutSpec;
import dev.rollout.server.guard.RolloutState;
import dev.rollout.server.guard.RolloutState.Evidence;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The latest guarded rollout of each flag. */
@Repository
public class Rollouts {

    private static final String COLUMNS =
            "flag_key, spec::text, status, stage, started_at, stage_started_at, finished_at, last_decision, evidence::text";

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public Rollouts(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public Optional<RolloutState> get(String flag) {
        return jdbc.sql("select " + COLUMNS + " from rollout where flag_key = ?")
                .param(flag)
                .query(this::row)
                .optional();
    }

    public List<RolloutState> all() {
        return jdbc.sql("select " + COLUMNS + " from rollout order by started_at desc")
                .query(this::row)
                .list();
    }

    public List<String> running() {
        return jdbc.sql("select flag_key from rollout where status = 'RUNNING'")
                .query(String.class)
                .list();
    }

    /** Locks the flag's rollout row, whatever its status (empty if the flag never had one). */
    public Optional<RolloutState> lock(String flag) {
        return jdbc.sql("select " + COLUMNS + " from rollout where flag_key = ? for update")
                .param(flag)
                .query(this::row)
                .optional();
    }

    /**
     * Locks the rollout if it is running and no other server instance is checking it right now: with several
     * instances, each running rollout is checked by one of them at a time, without waiting.
     */
    public Optional<RolloutState> lockRunning(String flag) {
        return jdbc.sql("select " + COLUMNS + " from rollout where flag_key = ? and status = 'RUNNING' "
                        + "for update skip locked")
                .param(flag)
                .query(this::row)
                .optional();
    }

    public void save(RolloutState r) {
        jdbc.sql("""
                        insert into rollout (flag_key, spec, status, stage, started_at, stage_started_at, finished_at,
                                             last_decision, evidence)
                        values (?, cast(? as jsonb), ?, ?, ?, ?, ?, ?, cast(? as jsonb))
                        on conflict (flag_key) do update set
                            spec = excluded.spec, status = excluded.status, stage = excluded.stage,
                            started_at = excluded.started_at, stage_started_at = excluded.stage_started_at,
                            finished_at = excluded.finished_at, last_decision = excluded.last_decision,
                            evidence = excluded.evidence""")
                .params(
                        r.flag(),
                        write(r.spec()),
                        r.status().name(),
                        r.stage(),
                        r.startedAt(),
                        r.stageStartedAt(),
                        r.finishedAt(),
                        r.lastDecision(),
                        write(r.evidence()))
                .update();
    }

    private RolloutState row(ResultSet rs, int i) throws SQLException {
        try {
            return new RolloutState(
                    rs.getString(1),
                    json.readValue(rs.getString(2), RolloutSpec.class),
                    RolloutState.Status.valueOf(rs.getString(3)),
                    rs.getInt(4),
                    rs.getObject(5, OffsetDateTime.class),
                    rs.getObject(6, OffsetDateTime.class),
                    rs.getObject(7, OffsetDateTime.class),
                    rs.getString(8),
                    rs.getString(9) == null
                            ? Map.of()
                            : json.readValue(rs.getString(9), new TypeReference<Map<String, Evidence>>() {}));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("corrupted rollout row for " + rs.getString(1), e);
        }
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
