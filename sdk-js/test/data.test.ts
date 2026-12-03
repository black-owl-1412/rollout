import { describe, expect, it } from "vitest";
import { FlagData } from "../src/data.js";
import type { Flag } from "../src/model.js";
import { SseParser } from "../src/sse.js";

const flag = (key: string, version: number, on = true): Flag => ({
  key,
  on,
  variations: [false, true],
  fallthrough: { variation: 1 },
  version,
});

describe("FlagData", () => {
  it("applies an update only if it is newer, deletes included", () => {
    let d = FlagData.of({ flags: { a: flag("a", 2) }, segments: {} });
    expect(d.put("flag", flag("a", 1, false)).flags.get("a")?.version).toBe(2);
    d = d.put("flag", flag("a", 3, false));
    expect(d.flags.get("a")?.on).toBe(false);
    d = d.delete("flag", "a", 4);
    expect(d.flags.has("a")).toBe(false);
    expect(d.put("flag", flag("a", 4)).flags.has("a")).toBe(false);
    expect(d.put("flag", flag("a", 5)).flags.has("a")).toBe(true);
  });

  it("rebuilds the evaluator when a segment changes", () => {
    const uses: Flag = {
      key: "f",
      on: true,
      variations: [false, true],
      rules: [{ id: "r", clauses: [{ op: "segmentMatch", values: ["staff"] }], serve: { variation: 1 } }],
      fallthrough: { variation: 0 },
      version: 1,
    };
    let d = FlagData.of({ flags: { f: uses }, segments: { staff: { key: "staff", version: 1 } } });
    expect(d.evaluator.evaluate(uses, { key: "ann" }, null).value).toBe(false);
    d = d.put("segment", { key: "staff", included: ["ann"], version: 2 });
    expect(d.evaluator.evaluate(uses, { key: "ann" }, null).value).toBe(true);
  });
});

describe("SseParser", () => {
  it("follows the event stream format", () => {
    const got: string[] = [];
    const p = new SseParser((event, data) => got.push(`${event}=${data}`));
    for (const line of [
      ":heartbeat",
      "",
      "event:put",
      'data:{"a":1}',
      "",
      "event: patch",
      "data: line one",
      "data: line two",
      "",
      "data: no event name",
      "",
      "event: empty",
      "",
    ]) {
      p.line(line);
    }
    expect(got).toEqual(['put={"a":1}', "patch=line one\nline two", "message=no event name"]);
  });
});
