// The flag model is the Node SDK's: one definition for the server's JSON everywhere in TypeScript.
export type {
  Clause,
  Context,
  Evaluation,
  Flag,
  Op,
  Rule,
  Segment,
  Serve,
  Target,
  WeightedVariation,
} from "../../sdk-js/src/model";

export interface AuditEntry {
  id: number;
  at: string;
  actor: string;
  kind: "flag" | "segment";
  key: string;
  action: "create" | "update" | "delete";
  version: number;
  before?: unknown;
  after?: unknown;
  note?: string;
}

export interface Stage {
  weight: number;
  minDuration: string;
  minSamples: number;
}

export interface Guard {
  metric: string;
  higherIsWorse: boolean;
  tolerance: number;
}

export interface RolloutSpec {
  from: number;
  to: number;
  stages: Stage[];
  guards: Guard[];
  alpha: number;
}

/** New variation minus old, with its always-valid interval; null bounds mean not enough data yet. */
export interface Evidence {
  difference: number | null;
  lower: number | null;
  upper: number | null;
  nNew: number;
  nOld: number;
}

export interface RolloutState {
  flag: string;
  spec: RolloutSpec;
  status: "RUNNING" | "COMPLETED" | "ROLLED_BACK" | "ABORTED";
  stage: number;
  startedAt: string;
  stageStartedAt: string;
  finishedAt?: string;
  lastDecision: string;
  evidence: Record<string, Evidence>;
}

export interface Results {
  flag: string;
  sinceVersion: number;
  control: number;
  alpha: number;
  srm?: {
    users: Record<string, number>;
    expectedShare: Record<string, number>;
    pValue: number;
    mismatch: boolean;
  };
  metrics: Record<
    string,
    {
      variations: { variation: number; n: number; mean: number | null }[];
      versusControl: {
        variation: number;
        difference: number | null;
        lower: number | null;
        upper: number | null;
        pValue: number;
      }[];
    }
  >;
}
