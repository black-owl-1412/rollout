import { vi } from "vitest";

export interface Call {
  method: string;
  url: string;
  body?: unknown;
  headers: Record<string, string>;
}

type Reply = { status?: number; body?: unknown };

/**
 * Replaces fetch with canned answers keyed by "METHOD /path" (the query string is optional in the key). A function
 * answer receives the request body. Every call is recorded.
 */
export function mockApi(routes: Record<string, unknown | ((body: unknown) => Reply)>): Call[] {
  const calls: Call[] = [];
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init: RequestInit = {}) => {
      const method = init.method ?? "GET";
      const body = init.body ? JSON.parse(init.body as string) : undefined;
      calls.push({ method, url, body, headers: init.headers as Record<string, string> });
      const route = routes[`${method} ${url}`] ?? routes[`${method} ${url.split("?")[0]}`];
      if (route === undefined)
        return new Response(JSON.stringify({ detail: `no mock for ${method} ${url}` }), { status: 404 });
      const reply: Reply =
        typeof route === "function" ? (route as (b: unknown) => Reply)(body) : { body: route };
      const status = reply.status ?? 200;
      return new Response(reply.body === undefined || status === 204 ? null : JSON.stringify(reply.body), {
        status,
      });
    }),
  );
  sessionStorage.setItem("rollout.session", JSON.stringify({ token: "t0ken", actor: "ann" }));
  return calls;
}
