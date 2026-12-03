const encoder = new TextEncoder();

/** MurmurHash3 x86_32 of the UTF-8 bytes of `text`, as an unsigned integer. Checked against spec/vectors.json. */
export function murmur3(text: string, seed = 0): number {
  const data = encoder.encode(text);
  const c1 = 0xcc9e2d51;
  const c2 = 0x1b873593;
  const blocks = data.length >>> 2;
  let h = seed >>> 0;
  for (let i = 0; i < blocks; i++) {
    const j = i * 4;
    let k = data[j] | (data[j + 1] << 8) | (data[j + 2] << 16) | (data[j + 3] << 24);
    k = Math.imul(k, c1);
    k = (k << 15) | (k >>> 17);
    k = Math.imul(k, c2);
    h ^= k;
    h = (h << 13) | (h >>> 19);
    h = (Math.imul(h, 5) + 0xe6546b64) | 0;
  }
  const tail = blocks * 4;
  const rest = data.length & 3;
  if (rest > 0) {
    let k = 0;
    if (rest === 3) k ^= data[tail + 2] << 16;
    if (rest >= 2) k ^= data[tail + 1] << 8;
    k ^= data[tail];
    k = Math.imul(k, c1);
    k = (k << 15) | (k >>> 17);
    k = Math.imul(k, c2);
    h ^= k;
  }
  h ^= data.length;
  h ^= h >>> 16;
  h = Math.imul(h, 0x85ebca6b);
  h ^= h >>> 13;
  h = Math.imul(h, 0xc2b2ae35);
  h ^= h >>> 16;
  return h >>> 0;
}

export const BUCKETS = 10_000;

/** A user's bucket for a flag, 0–9,999: the same in every SDK. */
export function bucket(flagKey: string, salt: string, value: string): number {
  return murmur3(`${flagKey}.${salt}.${value}`) % BUCKETS;
}

/**
 * The text a value is bucketed by: a string as it is, an integer in decimal. Anything else gives undefined, because
 * other languages print it differently (Java prints 42.0 as "42.0") and would put the user in another bucket.
 */
export function bucketText(value: unknown): string | undefined {
  if (typeof value === "string") return value;
  if (typeof value === "number" && Number.isSafeInteger(value)) return String(value);
  return undefined;
}
