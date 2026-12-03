import { percent, show } from "../format";
import type { Serve } from "../types";

/** One variation for everyone, or a percentage split. Weights are edited in percent, stored out of 10,000. */
export function ServeEditor(props: {
  serve: Serve | undefined;
  variations: unknown[];
  disabled?: boolean;
  onChange: (serve: Serve) => void;
}) {
  const { serve, variations } = props;
  const split = !!serve && (serve.variation === undefined || serve.variation === null);
  const weights = variations.map((_, i) => serve?.rollout?.find((wv) => wv.variation === i)?.weight ?? 0);
  const total = weights.reduce((a, b) => a + b, 0);
  const setWeight = (i: number, pct: number) => {
    const next = weights.map((w, j) => (j === i ? Math.round(pct * 100) : w));
    props.onChange({
      rollout: next.map((weight, variation) => ({ variation, weight })),
      bucketBy: serve?.bucketBy,
    });
  };
  return (
    <fieldset className="serve" disabled={props.disabled}>
      <label>
        <input
          type="radio"
          checked={!split}
          onChange={() => props.onChange({ variation: weights.indexOf(Math.max(...weights)) || 0 })}
        />
        serve
      </label>
      <select
        aria-label="variation"
        disabled={split}
        value={split ? "" : String(serve?.variation ?? 0)}
        onChange={(e) => props.onChange({ variation: Number(e.target.value) })}
      >
        {split && <option value=""></option>}
        {variations.map((v, i) => (
          <option key={i} value={i}>
            {show(v)}
          </option>
        ))}
      </select>
      <label>
        <input
          type="radio"
          checked={split}
          onChange={() =>
            props.onChange({
              rollout: variations.map((_, i) => ({
                variation: i,
                weight: i === (serve?.variation ?? 0) ? 10_000 : 0,
              })),
            })
          }
        />
        split by percentage
      </label>
      {split && (
        <div className="split">
          {variations.map((v, i) => (
            <label key={i} className="weight">
              <input
                type="number"
                min={0}
                max={100}
                step={0.01}
                aria-label={`percent for ${show(v)}`}
                value={weights[i] / 100}
                onChange={(e) => setWeight(i, Number(e.target.value))}
              />
              % <code>{show(v)}</code>
            </label>
          ))}
          <label className="weight">
            bucket by
            <input
              aria-label="bucket by"
              value={serve?.bucketBy ?? "key"}
              onChange={(e) => props.onChange({ ...serve, bucketBy: e.target.value })}
            />
          </label>
          {total !== 10_000 && (
            <p className="warn" role="status">
              The percentages add up to {percent(total)}, not 100 %.
            </p>
          )}
        </div>
      )}
    </fieldset>
  );
}
