import { ApiError } from "../api";

/** An error from the server, with every validation problem it listed. */
export function Problems(props: { error: unknown }) {
  if (!props.error) return null;
  const e = props.error;
  return (
    <div className="problems" role="alert">
      <strong>{e instanceof Error ? e.message : String(e)}</strong>
      {e instanceof ApiError && e.problems.length > 0 && (
        <ul>
          {e.problems.map((p) => (
            <li key={p}>{p}</li>
          ))}
        </ul>
      )}
    </div>
  );
}
