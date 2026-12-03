import { parseValues, showValues } from "../format";
import type { Clause, Op } from "../types";

const OPS: { op: Op; label: string }[] = [
  { op: "in", label: "is one of" },
  { op: "startsWith", label: "starts with" },
  { op: "endsWith", label: "ends with" },
  { op: "contains", label: "contains" },
  { op: "matches", label: "matches regex" },
  { op: "lessThan", label: "<" },
  { op: "lessThanOrEqual", label: "≤" },
  { op: "greaterThan", label: ">" },
  { op: "greaterThanOrEqual", label: "≥" },
  { op: "semVerEqual", label: "version =" },
  { op: "semVerLessThan", label: "version <" },
  { op: "semVerGreaterThan", label: "version >" },
  { op: "segmentMatch", label: "is in segment" },
];

/** The conditions of one rule: all must match. */
export function ClauseEditor(props: {
  clauses: Clause[];
  segments: string[];
  onChange: (clauses: Clause[]) => void;
}) {
  const set = (i: number, patch: Partial<Clause>) =>
    props.onChange(props.clauses.map((c, j) => (j === i ? { ...c, ...patch } : c)));
  return (
    <div className="clauses">
      {props.clauses.map((c, i) => (
        <div className="clause" key={i}>
          <span className="muted">{i === 0 ? "if" : "and"}</span>
          {c.op === "segmentMatch" ? (
            <span className="muted">the user</span>
          ) : (
            <input
              aria-label="attribute"
              placeholder="attribute"
              value={c.attribute ?? ""}
              onChange={(e) => set(i, { attribute: e.target.value })}
            />
          )}
          <select
            aria-label="negate"
            value={c.negate ? "not" : ""}
            onChange={(e) => set(i, { negate: e.target.value === "not" })}
          >
            <option value=""></option>
            <option value="not">not</option>
          </select>
          <select aria-label="operator" value={c.op} onChange={(e) => set(i, { op: e.target.value as Op })}>
            {OPS.map((o) => (
              <option key={o.op} value={o.op}>
                {o.label}
              </option>
            ))}
          </select>
          {c.op === "segmentMatch" ? (
            <select
              aria-label="segment"
              value={String(c.values?.[0] ?? "")}
              onChange={(e) => set(i, { values: [e.target.value] })}
            >
              <option value="">choose…</option>
              {props.segments.map((s) => (
                <option key={s}>{s}</option>
              ))}
            </select>
          ) : (
            <ValuesInput values={c.values ?? []} onChange={(values) => set(i, { values })} />
          )}
          <button
            type="button"
            className="link"
            aria-label="remove condition"
            onClick={() => props.onChange(props.clauses.filter((_, j) => j !== i))}
          >
            ✕
          </button>
        </div>
      ))}
      <button
        type="button"
        className="link"
        onClick={() => props.onChange([...props.clauses, { attribute: "", op: "in", values: [] }])}
      >
        + condition
      </button>
    </div>
  );
}

/** Edited as text and parsed on blur, so a half-typed `"a, b` is not split mid-way. */
function ValuesInput(props: { values: unknown[]; onChange: (values: unknown[]) => void }) {
  return (
    <input
      aria-label="values"
      className="values"
      placeholder='values: FR, DE  or  18  or  "quoted, text"'
      defaultValue={showValues(props.values)}
      key={showValues(props.values)}
      onBlur={(e) => props.onChange(parseValues(e.target.value))}
    />
  );
}
