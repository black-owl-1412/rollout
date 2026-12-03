import { useEffect, useState } from "react";
import { api } from "../api";
import { ClauseEditor } from "../components/ClauseEditor";
import { Problems } from "../components/Problems";
import { href } from "../router";
import type { Segment } from "../types";
import { useLoad } from "../useLoad";
import { History } from "./History";

export function SegmentList() {
  const segments = useLoad(() => api<Segment[]>("GET", "/api/segments"), []);
  const [key, setKey] = useState("");
  const [error, setError] = useState<unknown>(null);
  async function create(e: React.FormEvent) {
    e.preventDefault();
    try {
      await api("PUT", `/api/segments/${encodeURIComponent(key)}`, { key, version: 0 });
      window.location.hash = href("segments", key);
    } catch (err) {
      setError(err);
    }
  }
  return (
    <main>
      <h1>Segments</h1>
      <p className="muted">
        Groups of users that rules can refer to: listed keys, plus anyone matching a rule.
      </p>
      <Problems error={segments.error} />
      <ul className="list">
        {(segments.data ?? []).map((s) => (
          <li key={s.key}>
            <a href={href("segments", s.key)}>
              <code>{s.key}</code>
            </a>{" "}
            <span className="muted">
              {s.included?.length ?? 0} included, {s.excluded?.length ?? 0} excluded, {s.rules?.length ?? 0}{" "}
              rules
            </span>
          </li>
        ))}
      </ul>
      <form className="new" onSubmit={create}>
        <h2>New segment</h2>
        <input
          placeholder="key, e.g. beta-testers"
          value={key}
          onChange={(e) => setKey(e.target.value)}
          required
        />
        <button type="submit">Create</button>
        <Problems error={error} />
      </form>
    </main>
  );
}

export function SegmentPage(props: { segmentKey: string }) {
  const path = `/api/segments/${encodeURIComponent(props.segmentKey)}`;
  const [base, setBase] = useState<Segment>();
  const [draft, setDraft] = useState<Segment>();
  const [error, setError] = useState<unknown>(null);
  useEffect(() => {
    api<Segment>("GET", path).then(
      (s) => {
        setBase(s);
        setDraft(s);
      },
      (e) => setError(e),
    );
  }, [path]);
  if (!draft || !base)
    return <main>{error ? <Problems error={error} /> : <p className="muted">Loading…</p>}</main>;

  const unsaved = JSON.stringify(base) !== JSON.stringify(draft);
  const keys = (text: string) => text.split(/[,\s]+/).filter(Boolean);
  async function save() {
    setError(null);
    try {
      const stored = await api<Segment>("PUT", path, draft);
      setBase(stored);
      setDraft(stored);
    } catch (e) {
      setError(e);
    }
  }
  async function remove() {
    if (!window.confirm(`Delete segment ${props.segmentKey}?`)) return;
    try {
      await api("DELETE", `${path}?version=${base!.version}`);
      window.location.hash = href("segments");
    } catch (e) {
      setError(e);
    }
  }
  return (
    <main>
      <div className="toolbar">
        <h1>
          <code>{props.segmentKey}</code>
        </h1>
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
      <section>
        <label className="targets">
          Included
          <input
            defaultValue={(draft.included ?? []).join(", ")}
            key={`in-${base.version}`}
            onBlur={(e) => setDraft({ ...draft, included: keys(e.target.value) })}
            placeholder="context keys, separated by commas"
          />
        </label>
        <label className="targets">
          Excluded (wins over everything)
          <input
            defaultValue={(draft.excluded ?? []).join(", ")}
            key={`ex-${base.version}`}
            onBlur={(e) => setDraft({ ...draft, excluded: keys(e.target.value) })}
            placeholder="context keys, separated by commas"
          />
        </label>
      </section>
      <section>
        <h2>Rules</h2>
        <p className="muted">
          Anyone matching any rule is in the segment. Rules cannot refer to other segments.
        </p>
        {(draft.rules ?? []).map((r, i) => (
          <div className="rule" key={i}>
            <ClauseEditor
              clauses={r.clauses ?? []}
              segments={[]}
              onChange={(clauses) =>
                setDraft({ ...draft, rules: draft.rules!.map((x, j) => (j === i ? { clauses } : x)) })
              }
            />
            <button
              type="button"
              className="link"
              onClick={() => setDraft({ ...draft, rules: draft.rules!.filter((_, j) => j !== i) })}
            >
              remove rule
            </button>
          </div>
        ))}
        <button
          type="button"
          className="link"
          onClick={() =>
            setDraft({
              ...draft,
              rules: [...(draft.rules ?? []), { clauses: [{ attribute: "", op: "in", values: [] }] }],
            })
          }
        >
          + rule
        </button>
      </section>
      <section>
        <h2>History</h2>
        <History kind="segment" entityKey={props.segmentKey} refresh={base.version} />
      </section>
      <section>
        <button type="button" className="danger" onClick={() => void remove()}>
          Delete segment
        </button>
      </section>
    </main>
  );
}
