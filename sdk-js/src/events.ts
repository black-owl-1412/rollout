/** A metric report entry: the sums since the last report for one (flag version, variation, metric). */
export interface Summary {
  flag: string;
  version: number;
  variation: number;
  metric: string;
  n: number;
  sum: number;
  sumSq: number;
}

export const EXPOSURE = "$exposure";
const REMEMBERED_USERS = 50_000;
/** Past this many distinct sums waiting (the server has been unreachable for long), new ones are dropped. */
const MAX_PENDING = 10_000;

/**
 * Metric sums waiting to be sent: count, sum and sum of squares, all the server's statistics need. Exposures count
 * users: each user once per split, remembered for the last 50,000 users seen.
 */
export class Events {
  private pending = new Map<string, Summary>();
  private readonly seen = new Set<string>();
  dropped = 0;

  add(flag: string, version: number, variation: number, metric: string, value: number): void {
    this.merge({ flag, version, variation, metric, n: 1, sum: value, sumSq: value * value });
  }

  /** `splitId` changes whenever the split does, so a new split counts its users afresh. */
  exposure(flag: string, version: number, variation: number, splitId: number, contextKey: string): void {
    const id = `${flag}\u0000${splitId}\u0000${contextKey}`;
    if (this.seen.has(id)) return;
    this.seen.add(id);
    if (this.seen.size > REMEMBERED_USERS) this.seen.delete(this.seen.values().next().value as string);
    this.add(flag, version, variation, EXPOSURE, 1);
  }

  drain(): Summary[] {
    const out = [...this.pending.values()];
    this.pending = new Map();
    return out;
  }

  /** Puts back sums that could not be sent, to go with the next report. */
  restore(unsent: Summary[]): void {
    for (const s of unsent) this.merge(s);
  }

  private merge(s: Summary): void {
    const key = `${s.flag}\u0000${s.version}\u0000${s.variation}\u0000${s.metric}`;
    const current = this.pending.get(key);
    if (current) {
      current.n += s.n;
      current.sum += s.sum;
      current.sumSq += s.sumSq;
    } else if (this.pending.size >= MAX_PENDING) {
      this.dropped++;
    } else {
      this.pending.set(key, { ...s });
    }
  }
}
