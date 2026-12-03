import { mkdtempSync } from "node:fs";
import { createServer, type ServerResponse } from "node:http";
import type { AddressInfo } from "node:net";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import { RolloutClient } from "../src/client.js";

const KEY = "sdk-key-for-tests-only";
const quiet = { warn() {}, error() {} };
const alice = { key: "alice" };

const flag = (key: string, on: boolean, version: number) =>
  JSON.stringify({
    key,
    on,
    variations: [false, true],
    offVariation: 0,
    fallthrough: { variation: 1 },
    version,
  });
const snapshot = (...flags: string[]) =>
  `{"flags":{${flags.map((f) => `"${JSON.parse(f).key}":${f}`).join(",")}},"segments":{}}`;

/** A stand-in for the server's /sdk/stream: a full copy on connect, then whatever the test sends. */
class FakeServer {
  snapshot = snapshot();
  /** When false, connections get headers and then nothing: a silently dead network path. */
  responsive = true;
  connects = 0;
  private readonly open = new Set<ServerResponse>();
  private readonly server = createServer((req, res) => {
    this.connects++;
    if (req.headers.authorization !== `Bearer ${KEY}`) {
      res.writeHead(401).end();
      return;
    }
    res.writeHead(200, { "Content-Type": "text/event-stream" });
    res.flushHeaders();
    if (this.responsive) res.write(`event:put\ndata:${this.snapshot}\n\n`);
    this.open.add(res);
    res.on("close", () => this.open.delete(res));
  });

  async start(): Promise<string> {
    await new Promise<void>((resolve) => this.server.listen(0, "127.0.0.1", resolve));
    return `http://127.0.0.1:${(this.server.address() as AddressInfo).port}`;
  }

  send(event: string, data: string): void {
    for (const r of this.open) r.write(`event:${event}\ndata:${data}\n\n`);
  }

  /** Ends every open stream, as a server restart would. */
  dropConnections(): void {
    for (const r of this.open) r.end();
    this.open.clear();
  }

  async close(): Promise<void> {
    this.dropConnections();
    this.server.closeAllConnections();
    await new Promise((resolve) => this.server.close(resolve));
  }
}

async function eventually(condition: () => boolean): Promise<void> {
  const deadline = Date.now() + 10_000;
  while (!condition()) {
    if (Date.now() > deadline) throw new Error("condition not met within 10 s");
    await new Promise((r) => setTimeout(r, 10));
  }
}

const cleanup: (() => unknown)[] = [];
afterEach(async () => {
  for (const c of cleanup.splice(0).reverse()) await c();
});

async function setup(options: { cacheFile?: string } = {}) {
  const server = new FakeServer();
  const url = await server.start();
  cleanup.push(() => server.close());
  const client = await RolloutClient.start({
    serverUrl: url,
    sdkKey: KEY,
    readTimeoutMs: 400,
    logger: quiet,
    ...options,
  });
  cleanup.push(() => client.close());
  return { server, client, url };
}

describe("RolloutClient", () => {
  it("applies changes in version order only", async () => {
    const server = new FakeServer();
    server.snapshot = snapshot(flag("checkout", true, 1));
    const url = await server.start();
    cleanup.push(() => server.close());
    const client = await RolloutClient.start({ serverUrl: url, sdkKey: KEY, logger: quiet });
    cleanup.push(() => client.close());
    expect(client.status()).toBe("LIVE");
    expect(client.boolValue("checkout", alice, false)).toBe(true);

    server.send("patch", `{"kind":"flag","data":${flag("checkout", false, 2)}}`);
    await eventually(() => client.version("checkout") === 2);
    expect(client.boolValue("checkout", alice, true)).toBe(false);

    server.send("patch", `{"kind":"flag","data":${flag("checkout", true, 1)}}`);
    server.send("delete", `{"kind":"flag","key":"checkout","version":3}`);
    await eventually(() => client.version("checkout") === 0);
    server.send("patch", `{"kind":"flag","data":${flag("checkout", true, 2)}}`);
    server.send("patch", `{"kind":"flag","data":${flag("marker", true, 1)}}`);
    await eventually(() => client.version("marker") === 1);
    expect(client.evaluate("checkout", alice, "default")).toMatchObject({
      value: "default",
      error: "flag not found: checkout",
    });
  });

  it("keeps serving while disconnected and resyncs on reconnect", async () => {
    const { server, client } = await setup();
    server.send("patch", `{"kind":"flag","data":${flag("checkout", true, 1)}}`);
    await eventually(() => client.version("checkout") === 1);

    server.snapshot = snapshot(flag("checkout", false, 2));
    server.dropConnections();
    expect(client.boolValue("checkout", alice, false)).toBe(true);
    await eventually(() => client.version("checkout") === 2);
    expect(client.status()).toBe("LIVE");
  });

  it("replaces a connection that goes silent", async () => {
    const { server, client } = await setup();
    server.send("patch", `{"kind":"flag","data":${flag("checkout", true, 1)}}`);
    await eventually(() => client.version("checkout") === 1);
    server.responsive = false;
    server.snapshot = snapshot(flag("checkout", false, 2));
    const before = server.connects;
    await eventually(() => server.connects > before);
    expect(client.boolValue("checkout", alice, false)).toBe(true);
    server.responsive = true;
    await eventually(() => client.version("checkout") === 2);
  });

  it("starts from the cache file when the server is down", async () => {
    const cacheFile = join(mkdtempSync(join(tmpdir(), "rollout-")), "flags.json");
    const { server, client, url } = await setup({ cacheFile });
    server.send("patch", `{"kind":"flag","data":${flag("pricing", true, 4)}}`);
    await eventually(() => client.version("pricing") === 4);
    client.close();
    await server.close();

    const offline = await RolloutClient.start({
      serverUrl: url,
      sdkKey: KEY,
      cacheFile,
      startWaitMs: 200,
      logger: quiet,
    });
    cleanup.push(() => offline.close());
    expect(offline.status()).toBe("STALE");
    expect(offline.boolValue("pricing", alice, false)).toBe(true);
  });

  it("gives every flag its default with no server and no cache", async () => {
    const client = await RolloutClient.start({
      serverUrl: "http://127.0.0.1:9",
      sdkKey: KEY,
      startWaitMs: 100,
      logger: quiet,
    });
    cleanup.push(() => client.close());
    expect(client.status()).toBe("CONNECTING");
    expect(client.boolValue("checkout", alice, true)).toBe(true);
    expect(client.evaluate("checkout", alice, 7).error).toBe("no flags received yet: checkout");
  });

  it("never connects with a wrong key", async () => {
    const server = new FakeServer();
    const url = await server.start();
    cleanup.push(() => server.close());
    const client = await RolloutClient.start({
      serverUrl: url,
      sdkKey: "wrong",
      startWaitMs: 300,
      logger: quiet,
    });
    cleanup.push(() => client.close());
    expect(client.status()).toBe("CONNECTING");
    expect(server.connects).toBeGreaterThan(0);
  });
});
