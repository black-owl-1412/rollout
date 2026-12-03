import type { Flag, Serve } from "./types";

/** A variation's value as JSON, so true, "true" and {"a":1} are told apart. */
export function show(value: unknown): string {
  return JSON.stringify(value);
}

/**
 * What the user typed in a value field: JSON if it is valid JSON (30, true, "30", {"a":1}), otherwise the text
 * itself as a string, so `FR` needs no quotes.
 */
export function parseValue(text: string): unknown {
  const t = text.trim();
  try {
    return JSON.parse(t);
  } catch {
    return t;
  }
}

/** A comma-separated list of values: `FR, DE`, `18, 21`, or `"a, b", c` (commas inside quotes are kept). */
export function parseValues(text: string): unknown[] {
  const items: string[] = [];
  let current = "";
  let quoted = false;
  for (let i = 0; i < text.length; i++) {
    const ch = text[i];
    if (ch === "\\" && quoted && i + 1 < text.length) {
      current += ch + text[++i];
    } else if (ch === ",") {
      if (quoted) current += ch;
      else {
        items.push(current);
        current = "";
      }
    } else {
      if (ch === '"') quoted = !quoted;
      current += ch;
    }
  }
  items.push(current);
  return items
    .map((v) => v.trim())
    .filter((v) => v !== "")
    .map(parseValue);
}

/** The inverse of parseValues: a string is shown bare when typing it back gives the same string. */
export function showValues(values: unknown[] | undefined): string {
  return (values ?? [])
    .map((v) => (typeof v === "string" && !v.includes(",") && parseValue(v) === v ? v : show(v)))
    .join(", ");
}

/** 1234 basis points as "12.34 %". */
export function percent(basisPoints: number): string {
  return `${Number((basisPoints / 100).toFixed(2))} %`;
}

export function describeServe(flag: Flag, serve: Serve | undefined): string {
  if (!serve) return "nothing";
  const variations = flag.variations ?? [];
  if (serve.variation !== undefined && serve.variation !== null) return show(variations[serve.variation]);
  return (serve.rollout ?? [])
    .filter((wv) => wv.weight > 0)
    .map((wv) => `${percent(wv.weight)} ${show(variations[wv.variation])}`)
    .join(" · ");
}

export function when(iso: string): string {
  return new Date(iso).toLocaleString(undefined, { dateStyle: "medium", timeStyle: "medium" });
}

/** A number to 3 significant digits with its sign: +0.0412. */
export function signed(x: number | null): string {
  if (x === null) return "?";
  return (x > 0 ? "+" : "") + Number(x.toPrecision(3)).toString();
}
