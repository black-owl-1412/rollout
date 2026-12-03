/** Errors as the server reports them: a message for people, and every validation problem. */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    message: string,
    readonly problems: string[] = [],
  ) {
    super(message);
  }
}

export interface Session {
  token: string;
  /** Shown in the audit log as who made each change. */
  actor: string;
}

const KEY = "rollout.session";

// Session storage, not local storage: the admin token is forgotten when the tab closes.
export function loadSession(): Session | null {
  const raw = sessionStorage.getItem(KEY);
  return raw ? (JSON.parse(raw) as Session) : null;
}

export function saveSession(s: Session | null): void {
  if (s) sessionStorage.setItem(KEY, JSON.stringify(s));
  else sessionStorage.removeItem(KEY);
}

export async function api<T>(method: string, path: string, body?: unknown): Promise<T> {
  const session = loadSession();
  const response = await fetch(path, {
    method,
    headers: {
      Authorization: `Bearer ${session?.token ?? ""}`,
      "X-Actor": session?.actor ?? "admin",
      ...(body === undefined ? {} : { "Content-Type": "application/json" }),
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await response.text();
  const data = text ? JSON.parse(text) : undefined;
  if (!response.ok) {
    throw new ApiError(response.status, data?.detail ?? `HTTP ${response.status}`, data?.problems ?? []);
  }
  return data as T;
}
