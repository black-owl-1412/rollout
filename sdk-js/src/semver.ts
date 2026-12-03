const FORMAT =
  /^v?(0|[1-9]\d*)(?:\.(0|[1-9]\d*))?(?:\.(0|[1-9]\d*))?(?:-([0-9A-Za-z.-]+))?(?:\+[0-9A-Za-z.-]+)?$/;

interface SemVer {
  readonly core: readonly [bigint, bigint, bigint];
  readonly pre: readonly string[];
}

/** A semantic version, or undefined. A missing minor or patch counts as 0 ("2" is "2.0.0"). */
function parse(value: unknown): SemVer | undefined {
  if (typeof value !== "string") return undefined;
  const m = FORMAT.exec(value.trim());
  if (!m) return undefined;
  const pre = m[4] ? m[4].split(".") : [];
  while (pre.length > 0 && pre[pre.length - 1] === "") pre.pop(); // as Java's String.split does
  return { core: [BigInt(m[1]), BigInt(m[2] ?? 0), BigInt(m[3] ?? 0)], pre };
}

const NUMERIC = /^\d+$/;

function comparePre(a: string, b: string): number {
  const na = NUMERIC.test(a);
  const nb = NUMERIC.test(b);
  if (na && nb) return sign(BigInt(a) - BigInt(b));
  if (na) return -1; // numeric identifiers are lower than alphanumeric ones
  if (nb) return 1;
  return a < b ? -1 : a > b ? 1 : 0;
}

function sign(n: bigint): number {
  return n < 0n ? -1 : n > 0n ? 1 : 0;
}

/** -1, 0 or 1 by semver.org precedence; 2 when either side is not a version (so no operator matches). */
export function compareVersions(a: unknown, b: unknown): number {
  const x = parse(a);
  const y = parse(b);
  if (!x || !y) return 2;
  for (let i = 0; i < 3; i++) {
    const c = sign(x.core[i] - y.core[i]);
    if (c !== 0) return c;
  }
  // A pre-release is lower than the release itself: 1.0.0-rc.1 < 1.0.0.
  if (x.pre.length === 0 && y.pre.length === 0) return 0;
  if (x.pre.length === 0) return 1;
  if (y.pre.length === 0) return -1;
  for (let i = 0; i < Math.min(x.pre.length, y.pre.length); i++) {
    const c = comparePre(x.pre[i], y.pre[i]);
    if (c !== 0) return c;
  }
  return Math.sign(x.pre.length - y.pre.length);
}
