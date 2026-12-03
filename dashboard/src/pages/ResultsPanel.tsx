import { api } from "../api";
import { IntervalBar } from "../components/IntervalBar";
import { Problems } from "../components/Problems";
import { show } from "../format";
import type { Flag, Results } from "../types";
import { useLoad } from "../useLoad";

/** A/B results for the current split. The intervals stay valid however often this page is refreshed. */
export function ResultsPanel(props: { flag: Flag }) {
  const { flag } = props;
  const results = useLoad(
    () => api<Results>("GET", `/api/flags/${encodeURIComponent(flag.key)}/results`),
    [flag.key, flag.version],
    5000,
  );
  const r = results.data;
  if (!r) return <Problems error={results.error} />;
  const name = (v: number | string) => show((flag.variations ?? [])[Number(v)]);
  const metrics = Object.entries(r.metrics);
  return (
    <div className="results">
      <p className="muted">
        Data since version {r.sinceVersion}, when the current split began. Compared with {name(r.control)};
        intervals at {Math.round((1 - r.alpha) * 100)} %, valid at any time.
      </p>
      {r.srm && (
        <div className={r.srm.mismatch ? "problems" : "srm"} role={r.srm.mismatch ? "alert" : undefined}>
          {r.srm.mismatch && (
            <strong>
              Sample ratio mismatch (p = {r.srm.pValue.toExponential(1)}): users are not split as configured,
              so these results cannot be trusted. Look for a bug in assignment or in how exposures are
              reported.
            </strong>
          )}
          <p>
            Users:{" "}
            {Object.entries(r.srm.users)
              .map(
                ([v, n]) =>
                  `${name(v)} ${n.toLocaleString()} (expected ${Math.round(r.srm!.expectedShare[v] * 100)} %)`,
              )
              .join(" · ")}
          </p>
        </div>
      )}
      {metrics.length === 0 && (
        <p className="muted">
          No metrics for the current split yet. Applications report them with{" "}
          <code>track(evaluation, metric, value)</code>.
        </p>
      )}
      {metrics.map(([metric, m]) => (
        <table key={metric} className="evidence">
          <thead>
            <tr>
              <th>
                <code>{metric}</code>
              </th>
              <th>Samples</th>
              <th>Mean</th>
              <th>Versus {name(r.control)}</th>
            </tr>
          </thead>
          <tbody>
            {m.variations.map((v) => {
              const vs = m.versusControl.find((c) => c.variation === v.variation);
              return (
                <tr key={v.variation}>
                  <td>{name(v.variation)}</td>
                  <td>{v.n.toLocaleString()}</td>
                  <td>{v.mean === null ? "" : Number(v.mean.toPrecision(4))}</td>
                  <td>
                    {vs ? (
                      <IntervalBar lower={vs.lower} upper={vs.upper} estimate={vs.difference} />
                    ) : (
                      <span className="muted">control</span>
                    )}
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      ))}
    </div>
  );
}
