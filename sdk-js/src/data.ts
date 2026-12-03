import { Evaluator } from "./evaluator.js";
import { murmur3 } from "./hash.js";
import type { Flag, Segment } from "./model.js";

/** A full copy, as in the stream's `put` event and the cache file. */
export interface Snapshot {
  flags: Record<string, Flag>;
  segments: Record<string, Segment>;
}

/**
 * The SDK's copy of the flags. Immutable: each change builds a new one, so an evaluation always sees one consistent
 * copy. Versions are kept for deleted keys too, so an update older than a delete cannot bring a flag back.
 */
export class FlagData {
  static readonly EMPTY = FlagData.of({ flags: {}, segments: {} });

  /** Per flag, an id of its split: what decides who gets which variation in the fallthrough. */
  readonly splitIds: ReadonlyMap<string, number>;

  private constructor(
    readonly flags: ReadonlyMap<string, Flag>,
    readonly segments: ReadonlyMap<string, Segment>,
    private readonly versions: ReadonlyMap<string, number>,
    readonly evaluator: Evaluator,
  ) {
    this.splitIds = new Map(
      [...flags.values()].map((f) => [
        f.key,
        murmur3(JSON.stringify([f.salt || f.key, f.variations ?? [], f.fallthrough ?? null])),
      ]),
    );
  }

  static of(s: Snapshot): FlagData {
    const flags = new Map(Object.entries(s.flags ?? {}));
    const segments = new Map(Object.entries(s.segments ?? {}));
    const versions = new Map<string, number>();
    for (const f of flags.values()) versions.set(`flag/${f.key}`, f.version);
    for (const g of segments.values()) versions.set(`segment/${g.key}`, g.version);
    return new FlagData(flags, segments, versions, new Evaluator(segments.values()));
  }

  snapshot(): Snapshot {
    return { flags: Object.fromEntries(this.flags), segments: Object.fromEntries(this.segments) };
  }

  /** This copy with the flag or segment replaced, or this copy if it already has that version or a newer one. */
  put(kind: "flag" | "segment", doc: Flag | Segment): FlagData {
    const id = `${kind}/${doc.key}`;
    if (!this.newer(id, doc.version)) return this;
    const versions = new Map(this.versions).set(id, doc.version);
    if (kind === "flag") {
      return new FlagData(
        new Map(this.flags).set(doc.key, doc as Flag),
        this.segments,
        versions,
        this.evaluator,
      );
    }
    const segments = new Map(this.segments).set(doc.key, doc as Segment);
    return new FlagData(this.flags, segments, versions, new Evaluator(segments.values()));
  }

  delete(kind: "flag" | "segment", key: string, version: number): FlagData {
    const id = `${kind}/${key}`;
    if (!this.newer(id, version)) return this;
    const versions = new Map(this.versions).set(id, version);
    if (kind === "flag") {
      const flags = new Map(this.flags);
      flags.delete(key);
      return new FlagData(flags, this.segments, versions, this.evaluator);
    }
    const segments = new Map(this.segments);
    segments.delete(key);
    return new FlagData(this.flags, segments, versions, new Evaluator(segments.values()));
  }

  private newer(id: string, version: number): boolean {
    return version > (this.versions.get(id) ?? 0);
  }
}
