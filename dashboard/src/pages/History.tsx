import { api } from "../api";
import { Problems } from "../components/Problems";
import { href } from "../router";
import { when } from "../format";
import type { AuditEntry } from "../types";
import { useLoad } from "../useLoad";

/** The audit log, newest first: who changed what, and the guard's reasons for its own changes. */
export function History(props: {
  kind?: "flag" | "segment";
  entityKey?: string;
  refresh?: unknown;
  limit?: number;
}) {
  const query = new URLSearchParams();
  if (props.kind) query.set("kind", props.kind);
  if (props.entityKey) query.set("key", props.entityKey);
  query.set("limit", String(props.limit ?? 50));
  const log = useLoad(
    () => api<AuditEntry[]>("GET", `/api/audit?${query}`),
    [query.toString(), props.refresh],
  );
  return (
    <div>
      <Problems error={log.error} />
      <ol className="history">
        {(log.data ?? []).map((e) => (
          <li key={e.id}>
            <span className="muted">{when(e.at)}</span> <strong>{e.actor}</strong> {e.action}d{" "}
            {!props.entityKey && (
              <>
                {e.kind} <a href={href(e.kind === "flag" ? "flags" : "segments", e.key)}>{e.key}</a>{" "}
              </>
            )}
            <span className="muted">→ v{e.version}</span>
            {changed(e) && <span className="muted"> ({changed(e)})</span>}
            {e.note && <p className="note">{e.note}</p>}
          </li>
        ))}
      </ol>
    </div>
  );
}

/** Which top-level fields an update changed. */
function changed(e: AuditEntry): string {
  if (e.action !== "update" || !e.before || !e.after) return "";
  const before = e.before as Record<string, unknown>;
  const after = e.after as Record<string, unknown>;
  return Object.keys({ ...before, ...after })
    .filter((k) => k !== "version" && JSON.stringify(before[k]) !== JSON.stringify(after[k]))
    .join(", ");
}
