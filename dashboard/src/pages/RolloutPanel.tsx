import { useState } from "react";
import { api } from "../api";
import { IntervalBar } from "../components/IntervalBar";
import { Problems } from "../components/Problems";
import { percent, show, when } from "../format";
import type { Flag, Guard, RolloutSpec, RolloutState } from "../types";

const ENDED: Record<string, string> = {
  COMPLETED: "Completed",
  ROLLED_BACK: "Rolled back automatically",
  ABORTED: "Aborted",
};

export function RolloutPanel(props: {
  flag: Flag;
  rollout: RolloutState | null | undefined;
  unsaved: boolean;
  onChange: () => void;
}) {
  const { flag, rollout } = props;
  const [error, setError] = useState<unknown>(null);
  async function abort() {
    if (
      !window.confirm(
        `Abort the rollout and put everyone back on ${show(flag.variations?.[rollout!.spec.from])}?`,
      )
    ) {
      return;
    }
    setError(null);
    try {
      await api("POST", `/api/flags/${encodeURIComponent(flag.key)}/rollout/abort`);
    } catch (e) {
      setError(e);
    }
    props.onChange();
  }
  return (
    <div className="rollout">
      {rollout && (
        <>
          <Stages rollout={rollout} />
          <p className={`decision ${rollout.status}`}>
            {rollout.status !== "RUNNING" && <strong>{ENDED[rollout.status]}: </strong>}
            {rollout.lastDecision}
          </p>
          <Evidence rollout={rollout} />
          <p className="muted">
            Started {when(rollout.startedAt)}
            {rollout.status === "RUNNING"
              ? `; this stage since ${when(rollout.stageStartedAt)}`
              : rollout.finishedAt && `; ended ${when(rollout.finishedAt)}`}
          </p>
          {rollout.status === "RUNNING" && (
            <button type="button" className="danger" onClick={() => void abort()}>
              Abort and roll back
            </button>
          )}
        </>
      )}
      <Problems error={error} />
      {rollout?.status !== "RUNNING" && <StartForm {...props} />}
    </div>
  );
}

function Stages(props: { rollout: RolloutState }) {
  const { rollout } = props;
  const stages = [...rollout.spec.stages.map((s) => percent(s.weight)), "100 %"];
  return (
    <ol className="stages" aria-label="stages">
      {stages.map((label, i) => {
        const state =
          rollout.status === "COMPLETED" || i < rollout.stage
            ? "done"
            : i === rollout.stage && rollout.status === "RUNNING"
              ? "current"
              : i === rollout.stage && rollout.status !== "RUNNING"
                ? "stopped"
                : "";
        return (
          <li key={i} className={state} aria-current={state === "current" ? "step" : undefined}>
            {label}
          </li>
        );
      })}
    </ol>
  );
}

function Evidence(props: { rollout: RolloutState }) {
  const guards = props.rollout.spec.guards;
  return (
    <table className="evidence">
      <thead>
        <tr>
          <th>Guard metric</th>
          <th>New minus old (always-valid interval)</th>
          <th>Samples new / old</th>
        </tr>
      </thead>
      <tbody>
        {guards.map((g) => {
          const e = props.rollout.evidence[g.metric];
          return (
            <tr key={g.metric}>
              <td>
                <code>{g.metric}</code>{" "}
                <span className="muted">{g.higherIsWorse ? "lower is better" : "higher is better"}</span>
              </td>
              <td>
                {e ? (
                  <IntervalBar
                    lower={e.lower}
                    upper={e.upper}
                    estimate={e.difference}
                    higherIsWorse={g.higherIsWorse}
                  />
                ) : (
                  <span className="muted">no check yet</span>
                )}
              </td>
              <td>{e ? `${e.nNew.toLocaleString()} / ${e.nOld.toLocaleString()}` : ""}</td>
            </tr>
          );
        })}
      </tbody>
    </table>
  );
}

function StartForm(props: { flag: Flag; unsaved: boolean; onChange: () => void }) {
  const { flag } = props;
  const variations = flag.variations ?? [];
  const current = flag.fallthrough?.variation ?? flag.offVariation ?? 0;
  const [from, setFrom] = useState(current);
  const [to, setTo] = useState(variations.length > 1 ? (current === 0 ? 1 : 0) : 0);
  const [stages, setStages] = useState("1, 5, 25, 50");
  const [minutes, setMinutes] = useState(5);
  const [samples, setSamples] = useState(1000);
  const [guards, setGuards] = useState<Guard[]>([{ metric: "error", higherIsWorse: true, tolerance: 0 }]);
  const [alpha, setAlpha] = useState(0.05);
  const [error, setError] = useState<unknown>(null);

  async function start(e: React.FormEvent) {
    e.preventDefault();
    setError(null);
    const spec: RolloutSpec = {
      from,
      to,
      stages: stages
        .split(",")
        .map((s) => Number(s.trim()))
        .filter((p) => p > 0)
        .map((p) => ({ weight: Math.round(p * 100), minDuration: `PT${minutes}M`, minSamples: samples })),
      guards,
      alpha,
    };
    try {
      await api("POST", `/api/flags/${encodeURIComponent(flag.key)}/rollout`, spec);
      props.onChange();
    } catch (err) {
      setError(err);
    }
  }

  const blocked = !flag.on
    ? "Turn the flag on first: while it is off, nobody gets the fallthrough."
    : props.unsaved
      ? "Save or discard your changes first."
      : null;
  const setGuard = (i: number, patch: Partial<Guard>) =>
    setGuards(guards.map((g, j) => (j === i ? { ...g, ...patch } : g)));
  return (
    <form className="start" onSubmit={start}>
      <h3>Start a guarded rollout</h3>
      <p className="muted">
        Moves everyone else (the fallthrough) from one variation to another in stages. At each stage the guard
        metrics of users on the new variation are compared with those on the old one, continuously; if one is
        worse beyond its tolerance, everyone goes back to the old variation at once.
      </p>
      <div className="row">
        <label>
          From
          <select value={from} onChange={(e) => setFrom(Number(e.target.value))}>
            {variations.map((v, i) => (
              <option key={i} value={i}>
                {show(v)}
              </option>
            ))}
          </select>
        </label>
        <label>
          to
          <select value={to} onChange={(e) => setTo(Number(e.target.value))}>
            {variations.map((v, i) => (
              <option key={i} value={i}>
                {show(v)}
              </option>
            ))}
          </select>
        </label>
        <label>
          Stages (%)
          <input value={stages} onChange={(e) => setStages(e.target.value)} />
        </label>
        <label>
          Each stage at least
          <input
            type="number"
            min={0}
            value={minutes}
            onChange={(e) => setMinutes(Number(e.target.value))}
          />{" "}
          min
        </label>
        <label>
          and
          <input
            type="number"
            min={2}
            value={samples}
            onChange={(e) => setSamples(Number(e.target.value))}
          />{" "}
          samples
        </label>
      </div>
      {guards.map((g, i) => (
        <div className="row" key={i}>
          <label>
            Guard metric
            <input value={g.metric} onChange={(e) => setGuard(i, { metric: e.target.value })} />
          </label>
          <select
            aria-label="direction"
            value={g.higherIsWorse ? "lower" : "higher"}
            onChange={(e) => setGuard(i, { higherIsWorse: e.target.value === "lower" })}
          >
            <option value="lower">lower is better</option>
            <option value="higher">higher is better</option>
          </select>
          <label>
            tolerated worsening
            <input
              type="number"
              step="any"
              min={0}
              value={g.tolerance}
              onChange={(e) => setGuard(i, { tolerance: Number(e.target.value) })}
            />
          </label>
          <button type="button" className="link" onClick={() => setGuards(guards.filter((_, j) => j !== i))}>
            ✕
          </button>
        </div>
      ))}
      <div className="row">
        <button
          type="button"
          className="link"
          onClick={() => setGuards([...guards, { metric: "", higherIsWorse: true, tolerance: 0 }])}
        >
          + guard metric
        </button>
        <label>
          False rollback risk (α)
          <input
            type="number"
            step="0.01"
            min={0.001}
            max={0.2}
            value={alpha}
            onChange={(e) => setAlpha(Number(e.target.value))}
          />
        </label>
      </div>
      {blocked && <p className="warn">{blocked}</p>}
      <button type="submit" disabled={!!blocked || from === to}>
        Start rollout
      </button>
      <Problems error={error} />
    </form>
  );
}
