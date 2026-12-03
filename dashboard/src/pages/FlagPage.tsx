import { useEffect, useState } from "react";
import { api, ApiError } from "../api";
import { ClauseEditor } from "../components/ClauseEditor";
import { Problems } from "../components/Problems";
import { ServeEditor } from "../components/ServeEditor";
import { Switch } from "../components/Switch";
import { parseValue, show } from "../format";
import { href } from "../router";
import type { Flag, RolloutState, Rule, Segment, Target } from "../types";
import { useLoad } from "../useLoad";
import { History } from "./History";
import { ResultsPanel } from "./ResultsPanel";
import { RolloutPanel } from "./RolloutPanel";
import { TryIt } from "./TryIt";

const path = (key: string) => `/api/flags/${encodeURIComponent(key)}`;

/**
 * One flag. Edits build a draft, saved in one compare-and-set write: if someone (or the rollout guard) changed the
 * flag meanwhile, the save is refused instead of overwriting their change. The on/off switch applies at once.
 */
export function FlagPage(props: { flagKey: string }) {
  const { flagKey } = props;
  const [base, setBase] = useState<Flag>();
  const [draft, setDraft] = useState<Flag>();
  const [error, setError] = useState<unknown>(null);
  const segments = useLoad(() => api<Segment[]>("GET", "/api/segments"), []);
  const rollout = useLoad(
    () =>
      api<RolloutState>("GET", `${path(flagKey)}/rollout`).catch((e) =>
        e instanceof ApiError && e.status === 404 ? null : Promise.reject(e),
      ),
    [flagKey],
    2000,
  );

  async function load(keepDraft = false) {
    try {
      const flag = await api<Flag>("GET", path(flagKey));
      setBase(flag);
      setDraft((d) => (keepDraft && d && d.version === flag.version ? d : flag));
      setError(null);
    } catch (e) {
      setError(e);
    }
  }
  useEffect(() => void load(), [flagKey]);
  // The guard moves the flag; follow it unless there are unsaved edits (which a save would then refuse).
  const moved = `${rollout.data?.stage}/${rollout.data?.status}`;
  useEffect(() => {
    if (base && JSON.stringify(base) === JSON.stringify(draft)) void load();
  }, [moved]);

  if (!draft || !base)
    return <main>{error ? <Problems error={error} /> : <p className="muted">Loading…</p>}</main>;

  const unsaved = JSON.stringify(base) !== JSON.stringify(draft);
  const running = rollout.data?.status === "RUNNING";
  const variations = draft.variations ?? [];
  const segmentKeys = (segments.data ?? []).map((s) => s.key);
  const edit = (patch: Partial<Flag>) => setDraft({ ...draft, ...patch });

  async function save() {
    setError(null);
    try {
      const stored = await api<Flag>("PUT", path(flagKey), draft);
      setBase(stored);
      setDraft(stored);
    } catch (e) {
      setError(e);
    }
  }

  async function toggle(on: boolean) {
    setError(null);
    try {
      const stored = await api<Flag>("PUT", path(flagKey), { ...base, on });
      setBase(stored);
      setDraft({ ...draft!, on: stored.on, version: stored.version });
    } catch (e) {
      setError(e);
    }
  }

  async function remove() {
    if (!window.confirm(`Delete ${flagKey}? Applications will get their default value.`)) return;
    try {
      await api("DELETE", `${path(flagKey)}?version=${base!.version}`);
      window.location.hash = href("flags");
    } catch (e) {
      setError(e);
    }
  }

  return (
    <main className="flag">
      <div className="toolbar">
        <h1>
          <code>{flagKey}</code>
        </h1>
        <Switch on={base.on === true} label="flag on" onChange={(on) => void toggle(on)} />
        <span className="muted">v{base.version}</span>
        <span className="spacer" />
        {unsaved && (
          <>
            <button type="button" onClick={() => void save()}>
              Save
            </button>
            <button type="button" className="link" onClick={() => setDraft(base)}>
              Discard
            </button>
          </>
        )}
      </div>
      <Problems error={error} />
      {error instanceof ApiError && error.status === 409 && (
        <button type="button" onClick={() => void load()}>
          Reload (your unsaved changes will be lost)
        </button>
      )}

      <section>
        <h2>Variations</h2>
        <ol className="variations" start={0}>
          {variations.map((v, i) => (
            <li key={i}>
              <input
                aria-label={`variation ${i}`}
                defaultValue={show(v)}
                key={`${base.version}-${i}-${show(v)}`}
                onBlur={(e) =>
                  edit({ variations: variations.map((x, j) => (j === i ? parseValue(e.target.value) : x)) })
                }
              />
            </li>
          ))}
        </ol>
        <button type="button" className="link" onClick={() => edit({ variations: [...variations, ""] })}>
          + variation
        </button>
        <label>
          {" "}
          When off, serve{" "}
          <select
            value={draft.offVariation ?? 0}
            onChange={(e) => edit({ offVariation: Number(e.target.value) })}
          >
            {variations.map((v, i) => (
              <option key={i} value={i}>
                {show(v)}
              </option>
            ))}
          </select>
        </label>
      </section>

      <section>
        <h2>Individual targets</h2>
        {variations.map((v, i) => (
          <label key={i} className="targets">
            <code>{show(v)}</code> for
            <input
              placeholder="context keys, separated by commas"
              defaultValue={(draft.targets ?? []).find((t) => t.variation === i)?.keys?.join(", ") ?? ""}
              key={`${base.version}-${i}`}
              onBlur={(e) => edit({ targets: setTargets(draft.targets ?? [], i, e.target.value) })}
            />
          </label>
        ))}
      </section>

      <section>
        <h2>Rules</h2>
        <p className="muted">The first rule that matches decides; targets come before rules.</p>
        {(draft.rules ?? []).map((rule, i) => (
          <RuleEditor
            key={rule.id}
            rule={rule}
            index={i}
            count={draft.rules!.length}
            variations={variations}
            segments={segmentKeys}
            onChange={(r) => edit({ rules: replace(draft.rules!, i, r) })}
            onMove={(to) => edit({ rules: move(draft.rules!, i, to) })}
          />
        ))}
        <button
          type="button"
          className="link"
          onClick={() =>
            edit({
              rules: [
                ...(draft.rules ?? []),
                {
                  id: freshId(draft.rules ?? []),
                  clauses: [{ attribute: "", op: "in", values: [] }],
                  serve: { variation: 0 },
                },
              ],
            })
          }
        >
          + rule
        </button>
      </section>

      <section>
        <h2>Everyone else</h2>
        {running && (
          <p className="muted">A guarded rollout is moving this split; abort it to change it by hand.</p>
        )}
        <ServeEditor
          serve={draft.fallthrough}
          variations={variations}
          disabled={running}
          onChange={(fallthrough) => edit({ fallthrough })}
        />
      </section>

      <section>
        <h2>Who gets what</h2>
        <p className="muted">With the changes above, saved or not, evaluated by the SDKs' own code.</p>
        <TryIt flag={draft} segments={segments.data ?? []} />
      </section>

      <section>
        <h2>Guarded rollout</h2>
        <RolloutPanel
          flag={base}
          rollout={rollout.data}
          unsaved={unsaved}
          onChange={() => {
            void rollout.reload();
            void load(true);
          }}
        />
      </section>

      <section>
        <h2>Results</h2>
        <ResultsPanel flag={base} />
      </section>

      <section>
        <h2>History</h2>
        <History kind="flag" entityKey={flagKey} refresh={base.version} />
      </section>

      <section>
        <button type="button" className="danger" onClick={() => void remove()} disabled={running}>
          Delete flag
        </button>
      </section>
    </main>
  );
}

function RuleEditor(props: {
  rule: Rule;
  index: number;
  count: number;
  variations: unknown[];
  segments: string[];
  onChange: (rule: Rule | null) => void;
  onMove: (to: number) => void;
}) {
  const { rule, index } = props;
  return (
    <div className="rule">
      <div className="rule-head">
        <strong>{index + 1}.</strong>
        <input
          aria-label="rule id"
          value={rule.id}
          onChange={(e) => props.onChange({ ...rule, id: e.target.value })}
        />
        <span className="spacer" />
        <button type="button" className="link" disabled={index === 0} onClick={() => props.onMove(index - 1)}>
          ↑
        </button>
        <button
          type="button"
          className="link"
          disabled={index === props.count - 1}
          onClick={() => props.onMove(index + 1)}
        >
          ↓
        </button>
        <button type="button" className="link" onClick={() => props.onChange(null)}>
          remove rule
        </button>
      </div>
      <ClauseEditor
        clauses={rule.clauses ?? []}
        segments={props.segments}
        onChange={(clauses) => props.onChange({ ...rule, clauses })}
      />
      <ServeEditor
        serve={rule.serve}
        variations={props.variations}
        onChange={(serve) => props.onChange({ ...rule, serve })}
      />
    </div>
  );
}

function setTargets(targets: Target[], variation: number, text: string): Target[] {
  const keys = text
    .split(/[,\s]+/)
    .map((k) => k.trim())
    .filter(Boolean);
  const others = targets.filter((t) => t.variation !== variation);
  return keys.length ? [...others, { variation, keys }].sort((a, b) => a.variation - b.variation) : others;
}

function replace(rules: Rule[], i: number, rule: Rule | null): Rule[] {
  return rule ? rules.map((r, j) => (j === i ? rule : r)) : rules.filter((_, j) => j !== i);
}

function move(rules: Rule[], from: number, to: number): Rule[] {
  const next = [...rules];
  const [r] = next.splice(from, 1);
  next.splice(to, 0, r);
  return next;
}

function freshId(rules: Rule[]): string {
  let n = rules.length + 1;
  while (rules.some((r) => r.id === `rule-${n}`)) n++;
  return `rule-${n}`;
}
