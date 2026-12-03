import { bucket, bucketText } from "./hash.js";
import type { Clause, Context, Evaluation, Flag, Op, Reason, Segment, Serve } from "./model.js";
import { compareVersions } from "./semver.js";

class Malformed extends Error {}

/**
 * Evaluates flags in memory, by the same rules as the Java SDK (spec/cases.json). Never throws for bad data: a
 * malformed flag gives the caller's default value with reason ERROR, because a flag bug must not take the
 * application down.
 */
export class Evaluator {
  private readonly segments: ReadonlyMap<string, Segment>;
  private readonly patterns = new Map<string, RegExp>();

  constructor(segments: Iterable<Segment> = []) {
    this.segments = new Map([...segments].map((s) => [s.key, s]));
  }

  evaluate<T>(flag: Flag | undefined, context: Context, defaultValue: T): Evaluation<T | unknown> {
    if (!flag) return error(defaultValue, "flag not found");
    const e = this.decide(flag, context, defaultValue);
    e.flagKey = flag.key;
    e.flagVersion = flag.version;
    return e;
  }

  private decide<T>(flag: Flag, context: Context, defaultValue: T): Evaluation<T | unknown> {
    if (!context || typeof context.key !== "string" || context.key.trim() === "") {
      return error(defaultValue, "a context needs a key");
    }
    try {
      if (flag.on !== true) return serveIndex(flag, flag.offVariation ?? 0, "OFF", defaultValue);
      for (const t of flag.targets ?? []) {
        if ((t.keys ?? []).includes(context.key))
          return serveIndex(flag, t.variation, "TARGET", defaultValue);
      }
      for (const rule of flag.rules ?? []) {
        if (this.allMatch(rule.clauses ?? [], context)) {
          return this.serve(flag, rule.serve, context, "RULE_MATCH", defaultValue, rule.id);
        }
      }
      return this.serve(flag, flag.fallthrough, context, "FALLTHROUGH", defaultValue);
    } catch (e) {
      return error(defaultValue, `malformed flag ${flag.key}: ${e instanceof Error ? e.message : String(e)}`);
    }
  }

  private serve<T>(
    flag: Flag,
    serve: Serve | undefined,
    context: Context,
    reason: Reason,
    defaultValue: T,
    ruleId?: string,
  ): Evaluation<T | unknown> {
    if (!serve) return error(defaultValue, `flag ${flag.key} has nothing to serve`);
    if (serve.variation !== undefined && serve.variation !== null) {
      return serveIndex(flag, serve.variation, reason, defaultValue, ruleId);
    }
    const by = serve.bucketBy || "key";
    const value = get(context, by);
    if (value === undefined) {
      return error(defaultValue, `context has no attribute ${by} to bucket by in ${flag.key}`);
    }
    const text = bucketText(value);
    if (text === undefined) {
      return error(
        defaultValue,
        `attribute ${by} must be a string or an integer to bucket by in ${flag.key}`,
      );
    }
    const b = bucket(flag.key, flag.salt || flag.key, text);
    let cumulative = 0;
    for (const wv of serve.rollout ?? []) {
      cumulative += wv.weight;
      if (b < cumulative) return serveIndex(flag, wv.variation, reason, defaultValue, ruleId, b);
    }
    return error(defaultValue, `rollout weights of ${flag.key} do not add up to 10,000`);
  }

  private allMatch(clauses: Clause[], context: Context): boolean {
    return clauses.every((c) => this.matches(c, context));
  }

  private matches(clause: Clause, context: Context): boolean {
    const values = clause.values ?? [];
    let result: boolean;
    if (clause.op === "segmentMatch") {
      result = values.some((s) => this.inSegment(String(s), context));
    } else {
      const actual = clause.attribute === undefined ? undefined : get(context, clause.attribute);
      if (actual === undefined) return false; // a missing attribute never matches, even negated
      const actuals = Array.isArray(actual) ? actual : [actual];
      result = actuals.some((a) => values.some((v) => this.compare(clause.op, a, v)));
    }
    return (clause.negate === true) !== result;
  }

  private inSegment(key: string, context: Context): boolean {
    const s = this.segments.get(key);
    if (!s) throw new Malformed(`unknown segment ${key}`);
    if ((s.excluded ?? []).includes(context.key)) return false;
    if ((s.included ?? []).includes(context.key)) return true;
    for (const r of s.rules ?? []) {
      const clauses = r.clauses ?? [];
      if (clauses.some((c) => c.op === "segmentMatch")) {
        throw new Malformed(`segment ${key} refers to another segment`);
      }
      if (this.allMatch(clauses, context)) return true;
    }
    return false;
  }

  private compare(op: Op, a: unknown, b: unknown): boolean {
    switch (op) {
      case "in":
        return (typeof a === "string" || typeof a === "boolean" || typeof a === "number") && a === b;
      case "startsWith":
        return typeof a === "string" && typeof b === "string" && a.startsWith(b);
      case "endsWith":
        return typeof a === "string" && typeof b === "string" && a.endsWith(b);
      case "contains":
        return typeof a === "string" && typeof b === "string" && a.includes(b);
      case "matches":
        return typeof a === "string" && typeof b === "string" && this.pattern(b).test(a);
      case "lessThan":
        return typeof a === "number" && typeof b === "number" && a < b;
      case "lessThanOrEqual":
        return typeof a === "number" && typeof b === "number" && a <= b;
      case "greaterThan":
        return typeof a === "number" && typeof b === "number" && a > b;
      case "greaterThanOrEqual":
        return typeof a === "number" && typeof b === "number" && a >= b;
      case "semVerEqual":
        return compareVersions(a, b) === 0;
      case "semVerLessThan":
        return compareVersions(a, b) === -1;
      case "semVerGreaterThan":
        return compareVersions(a, b) === 1;
      default:
        throw new Malformed(`unknown operator ${String(op)}`);
    }
  }

  private pattern(source: string): RegExp {
    let p = this.patterns.get(source);
    if (!p) {
      try {
        p = new RegExp(source);
      } catch {
        throw new Malformed(`invalid regex ${source}`);
      }
      this.patterns.set(source, p);
    }
    return p;
  }
}

/**
 * "key" is the context key; anything else is an attribute. Only the object's own properties count (an attribute
 * called "constructor" must not find Object's), and null counts as missing, as in Java.
 */
function get(context: Context, attribute: string): unknown {
  if (attribute === "key") return context.key;
  const attributes = context.attributes;
  if (!attributes || !Object.hasOwn(attributes, attribute)) return undefined;
  const v = attributes[attribute];
  return v === null ? undefined : v;
}

function serveIndex<T>(
  flag: Flag,
  index: number,
  reason: Reason,
  defaultValue: T,
  ruleId?: string,
  b?: number,
): Evaluation<T | unknown> {
  const variations = flag.variations ?? [];
  if (!Number.isInteger(index) || index < 0 || index >= variations.length) {
    return error(defaultValue, `flag ${flag.key} has no variation ${index}`);
  }
  const e: Evaluation<unknown> = { value: variations[index], variation: index, reason };
  if (ruleId !== undefined) e.ruleId = ruleId;
  if (b !== undefined) e.bucket = b;
  return e;
}

function error<T>(defaultValue: T, message: string): Evaluation<T> {
  return { value: defaultValue, reason: "ERROR", error: message };
}
