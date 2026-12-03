import { useState } from "react";
import { loadSession, saveSession, type Session } from "./api";
import { FlagList } from "./pages/FlagList";
import { FlagPage } from "./pages/FlagPage";
import { History } from "./pages/History";
import { Login } from "./pages/Login";
import { SegmentList, SegmentPage } from "./pages/Segments";
import { href, useRoute } from "./router";

export function App() {
  const [session, setSession] = useState<Session | null>(loadSession());
  const route = useRoute();
  if (!session) return <Login onLogin={setSession} />;
  const [section, key] = route;
  return (
    <>
      <header>
        <a className="brand" href={href("flags")}>
          Rollout
        </a>
        <nav>
          <a href={href("flags")} aria-current={!section || section === "flags" ? "page" : undefined}>
            Flags
          </a>
          <a href={href("segments")} aria-current={section === "segments" ? "page" : undefined}>
            Segments
          </a>
          <a href={href("audit")} aria-current={section === "audit" ? "page" : undefined}>
            Audit log
          </a>
        </nav>
        <span className="spacer" />
        <span className="muted">{session.actor}</span>
        <button
          type="button"
          className="link"
          onClick={() => {
            saveSession(null);
            setSession(null);
          }}
        >
          Sign out
        </button>
      </header>
      {section === "flags" && key ? (
        <FlagPage key={key} flagKey={key} />
      ) : section === "segments" && key ? (
        <SegmentPage key={key} segmentKey={key} />
      ) : section === "segments" ? (
        <SegmentList />
      ) : section === "audit" ? (
        <main>
          <h1>Audit log</h1>
          <History limit={200} />
        </main>
      ) : (
        <FlagList />
      )}
    </>
  );
}
