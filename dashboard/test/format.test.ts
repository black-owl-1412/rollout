import { describe, expect, it } from "vitest";
import { parseValues, percent, showValues } from "../src/format";

describe("value lists", () => {
  it("parses JSON where it is JSON and keeps the rest as text", () => {
    expect(parseValues('FR, DE, 18, true, "30", {"a": 1}')).toEqual(["FR", "DE", 18, true, "30", { a: 1 }]);
  });

  it("keeps commas inside quotes, escaped quotes included", () => {
    expect(parseValues('"Paris, France", "say \\"hi\\", ok", x')).toEqual([
      "Paris, France",
      'say "hi", ok',
      "x",
    ]);
  });

  it("shows values so that typing them back gives the same values", () => {
    const values = ["FR", "30", 30, true, "true", "Paris, France", { a: 1 }, ""];
    expect(parseValues(showValues(values))).toEqual(values.filter((v) => v !== ""));
  });

  it("shows basis points as percentages", () => {
    expect(percent(150)).toBe("1.5 %");
    expect(percent(10_000)).toBe("100 %");
  });
});
