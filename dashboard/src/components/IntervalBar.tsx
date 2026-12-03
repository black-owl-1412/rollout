import { signed } from "../format";

/**
 * An always-valid interval for a difference (new minus old), drawn around zero. Red when it shows the new variation
 * worse, green when better, grey when it still includes zero (no evidence either way).
 */
export function IntervalBar(props: {
  lower: number | null;
  upper: number | null;
  estimate: number | null;
  higherIsWorse?: boolean;
}) {
  const { lower, upper, estimate } = props;
  if (lower === null || upper === null || estimate === null) {
    return <span className="muted">not enough data yet</span>;
  }
  const span = Math.max(Math.abs(lower), Math.abs(upper), 1e-12) * 1.15;
  const x = (v: number) => 120 + (v / span) * 110;
  const excludesZero = lower > 0 || upper < 0;
  const worse =
    excludesZero && (props.higherIsWorse === undefined ? false : props.higherIsWorse === lower > 0);
  const tone = !excludesZero
    ? "neutral"
    : props.higherIsWorse === undefined
      ? "clear"
      : worse
        ? "worse"
        : "better";
  return (
    <span className="interval">
      <svg width="240" height="22" role="img" aria-label={`from ${signed(lower)} to ${signed(upper)}`}>
        <line x1="10" x2="230" y1="11" y2="11" className="axis" />
        <line x1="120" x2="120" y1="3" y2="19" className="zero" />
        <line x1={x(lower)} x2={x(upper)} y1="11" y2="11" className={`range ${tone}`} />
        <circle cx={x(estimate)} cy="11" r="4" className={`point ${tone}`} />
      </svg>
      <span className="interval-text">
        {signed(estimate)}{" "}
        <span className="muted">
          ({signed(lower)} to {signed(upper)})
        </span>
      </span>
    </span>
  );
}
