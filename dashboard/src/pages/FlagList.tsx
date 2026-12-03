import { useState } from "react";
import { api } from "../api";
import { Problems } from "../components/Problems";
import { Switch } from "../components/Switch";
import { describeServe, parseValues, show } from "../format";
import { href } from "../router";
import type { Flag, RolloutState } from "../types";
import { useLoad } from "../useLoad";

const STATUS: Record<RolloutState["status"], string> = {
  RUNNING: "guarded rollout running",
  COMPLETED: "rollout completed",
  ROLLED_BACK: "rolled back",
  ABORTED: "rollout aborted",
};

export function FlagList() {
  const flags = useLoad(() => api<Flag[]>("GET", "/api/flags"), []);
  const rollouts = useLoad(() => api<RolloutState[]>("GET", "/api/rollouts"), [], 5000);
  const [filter, setFilter] = useState("");
  const [error, setError] = useState<unknown>(null);
  const status = new Map((rollouts.data ?? []).map((r) => [r.flag, r.status]));

  /** The kill switch: applied at once, no draft, no confirmation. */
  async function toggle(flag: Flag, on: boolean) {
    setError(null);
    try {
      await api("PUT", `/api/flags/${encodeURIComponent(flag.key)}`, { ...flag, on });
    } catch (e) {
      setError(e);
    }
    await flags.reload();
  }

  const shown = (flags.data ?? []).filter((f) => f.key.includes(filter.trim().toLowerCase()));
  return (
    <main>
      <div className="toolbar">
        <h1>Flags</h1>
        <input
          placeholder="filter"
          value={filter}
          onChange={(e) => setFilter(e.target.value)}
          aria-label="filter"
        />
      </div>
      <Problems error={error ?? flags.error} />
      <table className="flags">
        <thead>
          <tr>
            <th>Flag</th>
            <th>On</th>
            <th>Everyone else gets</th>
            <th>Rollout</th>
            <th>Version</th>
          </tr>
        </thead>
        <tbody>
          {shown.map((f) => (
            <tr key={f.key}>
              <td>
                <a href={href("flags", f.key)}>
                  <code>{f.key}</code>
                </a>
              </td>
              <td>
                <Switch on={f.on === true} label={`${f.key} on`} onChange={(on) => void toggle(f, on)} />
              </td>
              <td>
                {f.on
                  ? describeServe(f, f.fallthrough)
                  : `${show((f.variations ?? [])[f.offVariation ?? 0])} (off)`}
                {(f.rules?.length ?? 0) + (f.targets?.length ?? 0) > 0 && (
                  <span className="muted"> · {f.rules?.length ?? 0} rules</span>
                )}
              </td>
              <td>
                {status.has(f.key) && (
                  <span className={`badge ${status.get(f.key)}`}>{STATUS[status.get(f.key)!]}</span>
                )}
              </td>
              <td>v{f.version}</td>
            </tr>
          ))}
        </tbody>
      </table>
      {flags.data && shown.length === 0 && <p className="muted">No flags{filter && " match"}.</p>}
      <NewFlag onCreated={() => void flags.reload()} />
    </main>
  );
}

/** New flags start off: nothing changes for users until someone turns them on. */
function NewFlag(props: { onCreated: () => void }) {
  const [key, setKey] = useState("");
  const [variations, setVariations] = useState("false, true");
  const [error, setError] = useState<unknown>(null);
  async function create(e: React.FormEvent) {
    e.preventDefault();
    setError(null);
    try {
      await api("PUT", `/api/flags/${encodeURIComponent(key)}`, {
        key,
        on: false,
        variations: parseValues(variations),
        offVariation: 0,
        fallthrough: { variation: 0 },
        version: 0,
      });
      window.location.hash = href("flags", key);
      props.onCreated();
    } catch (err) {
      setError(err);
    }
  }
  return (
    <form className="new" onSubmit={create}>
      <h2>New flag</h2>
      <input
        placeholder="key, e.g. new-checkout"
        value={key}
        onChange={(e) => setKey(e.target.value)}
        required
      />
      <input aria-label="variations" value={variations} onChange={(e) => setVariations(e.target.value)} />
      <button type="submit">Create (off)</button>
      <Problems error={error} />
    </form>
  );
}
