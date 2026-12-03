import { useCallback, useEffect, useRef, useState } from "react";

export interface Loaded<T> {
  data?: T;
  error?: string;
  reload: () => Promise<void>;
}

/** Loads data on mount and when `deps` change, and again every `refreshMs` if given. */
export function useLoad<T>(load: () => Promise<T>, deps: unknown[], refreshMs?: number): Loaded<T> {
  const [state, setState] = useState<{ data?: T; error?: string }>({});
  const latest = useRef(load);
  latest.current = load;
  const reload = useCallback(async () => {
    try {
      const data = await latest.current();
      setState({ data });
    } catch (e) {
      setState((s) => ({ data: s.data, error: e instanceof Error ? e.message : String(e) }));
    }
  }, []);
  useEffect(() => {
    void reload();
    if (!refreshMs) return;
    const timer = setInterval(() => void reload(), refreshMs);
    return () => clearInterval(timer);
  }, deps);
  return { ...state, reload };
}
