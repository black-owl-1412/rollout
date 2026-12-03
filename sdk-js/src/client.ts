import { readFileSync, renameSync, writeFileSync } from "node:fs";
import { FlagData, type Snapshot } from "./data.js";
import type { Context, Evaluation, Flag, Segment } from "./model.js";
import { SseParser } from "./sse.js";

export type Status =
  /** No flags yet: evaluations return the default value. */
  | "CONNECTING"
  /** Connected and up to date. */
  | "LIVE"
  /** Serving the last flags received (or the cache file) while reconnecting. */
  | "STALE";

export interface ClientOptions {
  serverUrl: string;
  sdkKey: string;
  /** Where to keep the last flags received, for starting while the server is unreachable. */
  cacheFile?: string;
  /** How long `start` waits for the first flags (default 5,000 ms). */
  startWaitMs?: number;
  /** A connection silent this long is replaced (default 45,000 ms; the server sends a heartbeat every 15 s). */
  readTimeoutMs?: number;
  logger?: Pick<Console, "warn" | "error">;
}

/**
 * Evaluates flags in memory, with no network call per evaluation. A background connection receives the flags and
 * every change (server-sent events); if it drops, the client keeps serving what it has and reconnects with backoff.
 * With a cache file, the last flags received survive restarts.
 *
 * ```ts
 * const flags = await RolloutClient.start({ serverUrl, sdkKey, cacheFile: "flags.json" });
 * if (flags.boolValue("new-checkout", { key: userId }, false)) { ... }
 * ```
 */
export class RolloutClient {
  private data = FlagData.EMPTY;
  private state: Status = "CONNECTING";
  private closed = false;
  private abort?: AbortController;
  private lastActivity = 0;
  private wake?: () => void;
  private readonly firstData: Promise<void>;
  private gotFirstData!: () => void;
  private readonly watchdog: NodeJS.Timeout;
  private readonly log: Pick<Console, "warn" | "error">;
  private readonly readTimeoutMs: number;

  private constructor(private readonly options: ClientOptions) {
    this.log = options.logger ?? console;
    this.readTimeoutMs = options.readTimeoutMs ?? 45_000;
    this.firstData = new Promise((resolve) => (this.gotFirstData = resolve));
    this.loadCache();
    this.watchdog = setInterval(() => this.watch(), Math.max(50, this.readTimeoutMs / 4));
    this.watchdog.unref();
    void this.loop();
  }

  /** Starts the client and waits up to `startWaitMs` for the flags. Never fails because the server is down. */
  static async start(options: ClientOptions): Promise<RolloutClient> {
    const client = new RolloutClient(options);
    let timer: NodeJS.Timeout | undefined;
    await Promise.race([
      client.firstData,
      new Promise<void>((resolve) => (timer = setTimeout(resolve, options.startWaitMs ?? 5_000))),
    ]);
    clearTimeout(timer);
    return client;
  }

  /** The variation for this context, with the reason. Never throws, and never waits for the network. */
  evaluate<T>(flagKey: string, context: Context, defaultValue: T): Evaluation<T | unknown> {
    const d = this.data;
    const flag = d.flags.get(flagKey);
    if (!flag) {
      const why = this.state === "CONNECTING" ? "no flags received yet" : "flag not found";
      return { value: defaultValue, reason: "ERROR", error: `${why}: ${flagKey}` };
    }
    return d.evaluator.evaluate(flag, context, defaultValue);
  }

  boolValue(flagKey: string, context: Context, defaultValue: boolean): boolean {
    const v = this.evaluate(flagKey, context, defaultValue).value;
    return typeof v === "boolean" ? v : defaultValue;
  }

  stringValue(flagKey: string, context: Context, defaultValue: string): string {
    const v = this.evaluate(flagKey, context, defaultValue).value;
    return typeof v === "string" ? v : defaultValue;
  }

  numberValue(flagKey: string, context: Context, defaultValue: number): number {
    const v = this.evaluate(flagKey, context, defaultValue).value;
    return typeof v === "number" ? v : defaultValue;
  }

  status(): Status {
    return this.state;
  }

  /** The version of a flag this client has, or 0. */
  version(flagKey: string): number {
    return this.data.flags.get(flagKey)?.version ?? 0;
  }

  close(): void {
    this.closed = true;
    clearInterval(this.watchdog);
    this.abort?.abort();
    this.wake?.();
  }

  private async loop(): Promise<void> {
    const url = this.options.serverUrl.replace(/\/+$/, "") + "/sdk/stream";
    let failures = 0;
    while (!this.closed) {
      const abort = new AbortController();
      this.abort = abort;
      try {
        const response = await fetch(url, {
          headers: { Authorization: `Bearer ${this.options.sdkKey}`, Accept: "text/event-stream" },
          signal: abort.signal,
        });
        if (response.status !== 200 || !response.body) {
          await response.body?.cancel();
          throw new Error(
            response.status === 401 ? "the server refused the SDK key" : `HTTP ${response.status}`,
          );
        }
        this.lastActivity = Date.now();
        const parser = new SseParser((event, data) => this.onEvent(event, data));
        const decoder = new TextDecoder();
        let buffer = "";
        for await (const chunk of response.body) {
          this.lastActivity = Date.now();
          buffer += decoder.decode(chunk, { stream: true });
          let newline: number;
          while ((newline = buffer.indexOf("\n")) >= 0) {
            parser.line(buffer.slice(0, newline).replace(/\r$/, ""));
            buffer = buffer.slice(newline + 1);
          }
        }
        failures = this.state === "LIVE" ? 0 : failures + 1; // a normal end (server restart or stream timeout)
      } catch (e) {
        if (this.closed) return;
        failures++;
        this.log.warn(`rollout stream: ${e instanceof Error ? e.message : String(e)}; reconnecting`);
      } finally {
        this.abort = undefined;
      }
      if (this.state === "LIVE") this.state = "STALE";
      await this.sleep(backoffMs(failures));
    }
  }

  private onEvent(event: string, payload: string): void {
    try {
      if (event === "put") {
        this.data = FlagData.of(JSON.parse(payload) as Snapshot);
        this.state = "LIVE";
        this.gotFirstData();
      } else if (event === "patch") {
        const p = JSON.parse(payload) as { kind: "flag" | "segment"; data: Flag | Segment };
        this.data = this.data.put(p.kind, p.data);
      } else if (event === "delete") {
        const d = JSON.parse(payload) as { kind: "flag" | "segment"; key: string; version: number };
        this.data = this.data.delete(d.kind, d.key, d.version);
      } else {
        return;
      }
      this.saveCache();
    } catch (e) {
      // A malformed event is skipped; the next full copy (every reconnect) repairs anything missed.
      this.log.error(`rollout stream: could not apply a ${event} event`, e);
    }
  }

  private watch(): void {
    if (this.abort && Date.now() - this.lastActivity > this.readTimeoutMs) {
      this.log.warn(`rollout stream: silent for ${this.readTimeoutMs} ms; reconnecting`);
      this.abort.abort();
    }
  }

  private sleep(ms: number): Promise<void> {
    return new Promise((resolve) => {
      const timer = setTimeout(resolve, ms);
      this.wake = () => {
        clearTimeout(timer);
        resolve();
      };
    });
  }

  private loadCache(): void {
    const file = this.options.cacheFile;
    if (!file) return;
    try {
      this.data = FlagData.of(JSON.parse(readFileSync(file, "utf8")) as Snapshot);
      this.state = "STALE";
    } catch (e) {
      if ((e as NodeJS.ErrnoException).code !== "ENOENT") {
        this.log.warn(`rollout: ignoring unreadable cache file ${file}`);
      }
    }
  }

  /** Written to a temporary file and renamed into place, so a crash mid-write never leaves half a file. */
  private saveCache(): void {
    const file = this.options.cacheFile;
    if (!file) return;
    try {
      writeFileSync(`${file}.tmp`, JSON.stringify(this.data.snapshot()));
      renameSync(`${file}.tmp`, file);
    } catch (e) {
      this.log.warn(`rollout: could not write the cache file ${file}: ${String(e)}`);
    }
  }
}

/** 0.5 s doubling up to 30 s, with jitter so a fleet of clients does not reconnect in lockstep. */
export function backoffMs(failures: number): number {
  const max = Math.min(30_000, 500 * 2 ** Math.min(failures, 6));
  return max / 2 + Math.random() * (max / 2);
}
