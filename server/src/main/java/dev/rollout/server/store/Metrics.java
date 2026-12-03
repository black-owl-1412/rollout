package dev.rollout.server.store;

import dev.rollout.server.ApiException;
import dev.rollout.stats.Moments;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Metric sums from SDKs, added up per flag version, variation and metric. */
@Repository
public class Metrics {

    public static final String EXPOSURE = "$exposure";
    private static final Pattern METRIC = Pattern.compile("^(\\$exposure|[a-z0-9][a-z0-9._-]{0,63})$");
    private static final int MAX_BATCH = 1000;

    /** What an SDK sends: the sums since its last report, for one (flag version, variation, metric). */
    public record Summary(String flag, long version, int variation, String metric, long n, double sum, double sumSq) {}

    private final JdbcTemplate jdbc;

    public Metrics(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Adds the summaries in one batch. Summaries for a flag or version that does not exist are dropped, so a leaked
     * SDK key cannot fill the table with made-up flags.
     */
    public void add(List<Summary> summaries) {
        if (summaries.size() > MAX_BATCH) throw ApiException.badRequest("at most " + MAX_BATCH + " summaries per call");
        List<String> problems = new ArrayList<>();
        for (int i = 0; i < summaries.size(); i++) {
            Summary s = summaries.get(i);
            String where = "summary " + (i + 1) + ": ";
            if (s.flag() == null
                    || s.metric() == null
                    || !METRIC.matcher(s.metric()).matches()) {
                problems.add(where + "needs a flag and a metric name (lower-case letters, digits, '.', '_', '-')");
            }
            if (s.version() < 1 || s.variation() < 0 || s.n() < 1) {
                problems.add(where + "version and n must be at least 1, variation at least 0");
            }
            if (!Double.isFinite(s.sum()) || !Double.isFinite(s.sumSq()) || s.sumSq() < 0) {
                problems.add(where + "sum and sumSq must be finite, sumSq not negative");
            }
        }
        if (!problems.isEmpty()) throw ApiException.invalid(problems);
        jdbc.batchUpdate("""
                insert into metric (flag_key, flag_version, variation, metric, n, sum, sum_sq)
                select ?, ?, ?, ?, ?, ?, ?
                where exists (select 1 from flag where key = ? and version >= ? and not deleted)
                on conflict (flag_key, flag_version, variation, metric) do update
                set n = metric.n + excluded.n, sum = metric.sum + excluded.sum, sum_sq = metric.sum_sq + excluded.sum_sq
                """, summaries, summaries.size(), (ps, s) -> {
            ps.setString(1, s.flag());
            ps.setLong(2, s.version());
            ps.setInt(3, s.variation());
            ps.setString(4, s.metric());
            ps.setLong(5, s.n());
            ps.setDouble(6, s.sum());
            ps.setDouble(7, s.sumSq());
            ps.setString(8, s.flag());
            ps.setLong(9, s.version());
        });
    }

    /** Per metric, per variation: everything recorded for the flag from {@code sinceVersion} on. */
    public Map<String, Map<Integer, Moments>> since(String flag, long sinceVersion) {
        Map<String, Map<Integer, Moments>> out = new HashMap<>();
        jdbc.query(
                """
                select metric, variation, sum(n), sum(sum), sum(sum_sq) from metric
                where flag_key = ? and flag_version >= ?
                group by metric, variation
                """,
                rs -> {
                    out.computeIfAbsent(rs.getString(1), k -> new HashMap<>())
                            .put(rs.getInt(2), new Moments(rs.getLong(3), rs.getDouble(4), rs.getDouble(5)));
                },
                flag,
                sinceVersion);
        return out;
    }
}
