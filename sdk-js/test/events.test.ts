import { describe, expect, it } from "vitest";
import { EXPOSURE, Events, REMEMBERED_USERS, type Summary } from "../src/events.js";

describe("exposures", () => {
  // Two experiments, each with as many users as a flag remembers, all seen twice. Each user is one exposure per
  // flag: the users of one experiment do not push those of the other out of memory.
  it("counts each user once per flag and split", () => {
    const events = new Events();
    for (let round = 0; round < 2; round++) {
      for (let u = 0; u < REMEMBERED_USERS; u++) {
        events.exposure("search", 1, u % 2, 11, `user-${u}`);
        events.exposure("checkout", 1, u % 2, 22, `user-${u}`);
      }
    }
    // A new split of one flag counts its users afresh.
    events.exposure("checkout", 2, 1, 23, "user-0");
    const sent = events.drain();
    expect(exposures(sent, "search", 1)).toBe(REMEMBERED_USERS);
    expect(exposures(sent, "checkout", 1)).toBe(REMEMBERED_USERS);
    expect(exposures(sent, "checkout", 2)).toBe(1);
  });
});

function exposures(sent: Summary[], flag: string, version: number): number {
  return sent
    .filter((s) => s.flag === flag && s.version === version && s.metric === EXPOSURE)
    .reduce((n, s) => n + s.n, 0);
}
