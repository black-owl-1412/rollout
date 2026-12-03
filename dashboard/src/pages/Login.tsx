import { useState } from "react";
import { api, saveSession, type Session } from "../api";
import { Problems } from "../components/Problems";

export function Login(props: { onLogin: (s: Session) => void }) {
  const [token, setToken] = useState("");
  const [actor, setActor] = useState("");
  const [error, setError] = useState<unknown>(null);
  async function submit(e: React.FormEvent) {
    e.preventDefault();
    const session = { token: token.trim(), actor: actor.trim() || "admin" };
    saveSession(session);
    try {
      await api("GET", "/api/flags");
      props.onLogin(session);
    } catch (err) {
      saveSession(null);
      setError(err);
    }
  }
  return (
    <form className="login" onSubmit={submit}>
      <h1>Rollout</h1>
      <label>
        Admin token
        <input type="password" value={token} onChange={(e) => setToken(e.target.value)} autoFocus required />
      </label>
      <label>
        Your name, for the audit log
        <input value={actor} onChange={(e) => setActor(e.target.value)} placeholder="admin" />
      </label>
      <button type="submit">Sign in</button>
      <Problems error={error} />
    </form>
  );
}
