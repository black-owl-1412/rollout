/** The flag data model, as the server sends it. The same JSON as the Java SDK's `Model`. */

export type Op =
  | "in"
  | "startsWith"
  | "endsWith"
  | "contains"
  | "matches"
  | "lessThan"
  | "lessThanOrEqual"
  | "greaterThan"
  | "greaterThanOrEqual"
  | "semVerEqual"
  | "semVerLessThan"
  | "semVerGreaterThan"
  | "segmentMatch";

/** `attribute op values`: matches if the attribute matches any value; `negate` inverts the result. */
export interface Clause {
  attribute?: string;
  op: Op;
  values?: unknown[];
  negate?: boolean;
}

export interface WeightedVariation {
  variation: number;
  /** Out of 10,000 (basis points). */
  weight: number;
}

/** One variation for everyone, or a percentage split. */
export interface Serve {
  variation?: number | null;
  rollout?: WeightedVariation[];
  /** The context attribute users are bucketed by (default "key"). */
  bucketBy?: string;
}

export interface Rule {
  id: string;
  clauses?: Clause[];
  serve?: Serve;
}

export interface Target {
  variation: number;
  keys?: string[];
}

export interface Flag {
  key: string;
  salt?: string;
  on?: boolean;
  variations?: unknown[];
  offVariation?: number;
  targets?: Target[];
  rules?: Rule[];
  fallthrough?: Serve;
  version: number;
}

export interface Segment {
  key: string;
  included?: string[];
  excluded?: string[];
  rules?: { clauses?: Clause[] }[];
  version: number;
}

/** Who a flag is evaluated for: a stable key and any attributes rules can use. */
export interface Context {
  key: string;
  attributes?: Record<string, unknown>;
}

export type Reason = "OFF" | "TARGET" | "RULE_MATCH" | "FALLTHROUGH" | "ERROR";

/**
 * The value served and why. `flagKey` and `flagVersion` say which flag version decided it, so metrics can be
 * credited to the variation the user really got. `bucket` is set when a percentage rollout decided it; `error` when
 * the reason is ERROR.
 */
export interface Evaluation<T = unknown> {
  flagKey?: string;
  flagVersion?: number;
  value: T;
  variation?: number;
  reason: Reason;
  ruleId?: string;
  bucket?: number;
  error?: string;
}
