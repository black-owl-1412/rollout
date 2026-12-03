import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { Evaluator } from "../src/evaluator.js";
import { bucket, murmur3 } from "../src/hash.js";
import type { Clause, Context, Flag, Segment } from "../src/model.js";

const read = (name: string) =>
  JSON.parse(readFileSync(new URL(`../../spec/${name}`, import.meta.url), "utf8"));

/** spec/vectors.json comes from an independent Python implementation; the Java SDK passes the same file. */
describe("shared vectors", () => {
  const vectors = read("vectors.json");

  it("hashes", () => {
    for (const v of vectors.hashes) expect(murmur3(v.text, v.seed), v.text).toBe(v.hash);
  });

  it("buckets", () => {
    for (const v of vectors.buckets) expect(bucket(v.flag, v.salt, v.value)).toBe(v.bucket);
  });

  it("evaluations", () => {
    const flags = new Map<string, Flag>(vectors.flags.map((f: Flag) => [f.key, f]));
    const evaluator = new Evaluator();
    for (const v of vectors.evaluations) {
      const e = evaluator.evaluate(flags.get(v.flag), v.context as Context, "default");
      const what = `${v.flag} for ${JSON.stringify(v.context)}`;
      expect(e.reason, what).toBe(v.reason);
      expect(e.variation ?? null, what).toBe(v.variation);
      expect(e.bucket ?? null, what).toBe(v.bucket);
    }
  });
});

interface ClauseCase {
  name: string;
  clause: Clause;
  context: Context;
  expect: boolean | "error";
}

interface FlagCase {
  name: string;
  flag: Flag;
  context: Context;
  expect: { value: unknown; variation?: number; reason: string; ruleId?: string };
}

/** spec/cases.json: the evaluation rules, one case each. */
describe("conformance cases", () => {
  const cases = read("cases.json") as {
    segments: Record<string, Segment>;
    clauses: ClauseCase[];
    flags: FlagCase[];
  };
  const evaluator = new Evaluator(Object.values(cases.segments));

  it.each(cases.clauses)("$name", ({ clause, context, expect: expected }) => {
    const flag: Flag = {
      key: "clause-test",
      on: true,
      variations: [false, true],
      offVariation: 0,
      rules: [{ id: "r", clauses: [clause], serve: { variation: 1 } }],
      fallthrough: { variation: 0 },
      version: 1,
    };
    const e = evaluator.evaluate(flag, context, "default");
    if (expected === "error") {
      expect(e.reason).toBe("ERROR");
    } else {
      expect(e.reason).not.toBe("ERROR");
      expect(e.variation === 1).toBe(expected);
    }
  });

  it.each(cases.flags)("$name", ({ flag, context, expect: expected }) => {
    const e = evaluator.evaluate(flag, context, "default");
    expect(e.reason).toBe(expected.reason);
    expect(e.value).toEqual(expected.value);
    expect(e.variation).toBe(expected.variation);
    expect(e.ruleId).toBe(expected.ruleId);
  });
});

describe("JavaScript-specific inputs", () => {
  const flag: Flag = {
    key: "f",
    on: true,
    variations: [false, true],
    rules: [
      {
        id: "r",
        clauses: [{ attribute: "constructor", op: "in", values: ["x"], negate: true }],
        serve: { variation: 1 },
      },
    ],
    fallthrough: { variation: 0 },
    version: 1,
  };

  it("does not read inherited properties as attributes", () => {
    // Were Object's constructor seen as the attribute, the negated clause would match.
    expect(new Evaluator().evaluate(flag, { key: "u", attributes: {} }, null).variation).toBe(0);
  });

  it("refuses a context without a key instead of throwing", () => {
    expect(new Evaluator().evaluate(flag, { key: " " }, "d")).toMatchObject({ value: "d", reason: "ERROR" });
  });
});
