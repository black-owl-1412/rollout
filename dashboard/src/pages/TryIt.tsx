import { useMemo, useState } from "react";
import { Evaluator } from "../../../sdk-js/src/evaluator";
import { show } from "../format";
import type { Evaluation, Flag, Segment } from "../types";

/**
 * Who gets what: evaluates the flag as edited (saved or not) for a context, with the SDKs' own evaluator, and says
 * why.
 */
export function TryIt(props: { flag: Flag; segments: Segment[] }) {
  const [key, setKey] = useState("user-1");
  const [attributes, setAttributes] = useState('{ "country": "FR" }');
  const evaluator = useMemo(() => new Evaluator(props.segments), [props.segments]);
  let parsed: Record<string, unknown> | null = null;
  try {
    const value = attributes.trim() ? JSON.parse(attributes) : {};
    if (value && typeof value === "object" && !Array.isArray(value)) parsed = value;
  } catch {
    parsed = null;
  }
  const result =
    parsed && key.trim() ? evaluator.evaluate(props.flag, { key, attributes: parsed }, null) : null;
  return (
    <div className="tryit">
      <label>
        Context key <input value={key} onChange={(e) => setKey(e.target.value)} aria-label="context key" />
      </label>
      <label>
        Attributes (JSON)
        <textarea
          rows={2}
          value={attributes}
          onChange={(e) => setAttributes(e.target.value)}
          aria-label="attributes"
        />
      </label>
      {parsed === null && <p className="warn">Attributes must be a JSON object.</p>}
      {result && (
        <p className="verdict" role="status">
          <strong>{result.reason === "ERROR" ? "error" : show(result.value)}</strong>{" "}
          {why(result, props.flag)}
        </p>
      )}
    </div>
  );
}

function why(e: Evaluation, flag: Flag): string {
  switch (e.reason) {
    case "OFF":
      return "because the flag is off";
    case "TARGET":
      return "because this key is targeted individually";
    case "RULE_MATCH":
      return e.bucket === undefined
        ? `because rule ${e.ruleId} matches`
        : `because rule ${e.ruleId} matches, and the user's bucket is ${e.bucket} of 10,000`;
    case "FALLTHROUGH":
      return e.bucket === undefined
        ? "because no target or rule applies"
        : `because no target or rule applies, and the user's bucket is ${e.bucket} of 10,000 (bucketed by ${flag.fallthrough?.bucketBy ?? "key"})`;
    default:
      return `: ${e.error}; the application gets its default value`;
  }
}
