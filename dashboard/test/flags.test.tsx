import { fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { FlagList } from "../src/pages/FlagList";
import { FlagPage } from "../src/pages/FlagPage";
import type { Flag } from "../src/types";
import { mockApi } from "./mockApi";

const checkout: Flag = {
  key: "new-checkout",
  salt: "new-checkout",
  on: true,
  variations: [false, true],
  offVariation: 0,
  targets: [],
  rules: [
    {
      id: "staff",
      clauses: [{ attribute: "email", op: "endsWith", values: ["@shop.dev"] }],
      serve: { variation: 1 },
    },
  ],
  fallthrough: {
    rollout: [
      { variation: 1, weight: 500 },
      { variation: 0, weight: 9500 },
    ],
    bucketBy: "key",
  },
  version: 7,
};

describe("flag list", () => {
  it("shows what everyone gets and turns a flag off at once", async () => {
    const calls = mockApi({
      "GET /api/flags": [checkout],
      "GET /api/rollouts": [{ flag: "new-checkout", status: "ROLLED_BACK" }],
      "PUT /api/flags/new-checkout": (body: unknown) => ({ body: { ...(body as Flag), version: 8 } }),
    });
    render(<FlagList />);
    const row = (await screen.findByText("new-checkout")).closest("tr")!;
    expect(within(row).getByText("5 % true · 95 % false")).toBeTruthy();
    await waitFor(() => expect(within(row).getByText("rolled back")).toBeTruthy());

    fireEvent.click(within(row).getByRole("switch"));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    const put = calls.find((c) => c.method === "PUT")!;
    expect(put.body).toMatchObject({ on: false, version: 7 });
    expect(put.headers.Authorization).toBe("Bearer t0ken");
    expect(put.headers["X-Actor"]).toBe("ann");
  });
});

describe("flag page", () => {
  const routes = {
    "GET /api/flags/new-checkout": checkout,
    "GET /api/segments": [],
    "GET /api/flags/new-checkout/rollout": { status: 404, body: { detail: "no rollout" } },
    "GET /api/flags/new-checkout/results": {
      flag: "new-checkout",
      sinceVersion: 7,
      control: 0,
      alpha: 0.05,
      metrics: {},
    },
    "GET /api/audit": [],
  };

  it("explains who gets what with the SDKs' evaluator, before saving", async () => {
    mockApi({ ...routes, "GET /api/flags/new-checkout/rollout": () => ({ status: 404, body: {} }) });
    render(<FlagPage flagKey="new-checkout" />);
    const attributes = await screen.findByLabelText("attributes");
    fireEvent.change(attributes, { target: { value: '{ "email": "ann@shop.dev" }' } });
    expect(screen.getByRole("status").textContent).toBe("true because rule staff matches");

    fireEvent.change(attributes, { target: { value: "{}" } });
    expect(screen.getByRole("status").textContent).toMatch(
      /^(true|false) because no target or rule applies, and the user's bucket is \d+ of 10,000/,
    );
  });

  it("warns while a split does not add up to 100 %", async () => {
    mockApi({ ...routes, "GET /api/flags/new-checkout/rollout": () => ({ status: 404, body: {} }) });
    render(<FlagPage flagKey="new-checkout" />);
    const percentTrue = (await screen.findAllByLabelText("percent for true")).at(-1)!;
    fireEvent.change(percentTrue, { target: { value: "10" } });
    expect(screen.getByText("The percentages add up to 105 %, not 100 %.")).toBeTruthy();
  });

  it("saves against the version it loaded and reports a conflict instead of overwriting", async () => {
    const calls = mockApi({
      ...routes,
      "GET /api/flags/new-checkout/rollout": () => ({ status: 404, body: {} }),
      "PUT /api/flags/new-checkout": () => ({
        status: 409,
        body: {
          detail: "flag new-checkout is at version 8, not 7: it changed since you read it; reload and retry",
        },
      }),
    });
    render(<FlagPage flagKey="new-checkout" />);
    fireEvent.change(await screen.findByLabelText("rule id"), { target: { value: "employees" } });
    fireEvent.click(screen.getByText("Save"));
    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent",
      "flag new-checkout is at version 8, not 7: it changed since you read it; reload and retry",
    );
    expect(screen.getByText("Reload (your unsaved changes will be lost)")).toBeTruthy();
    const put = calls.find((c) => c.method === "PUT")!;
    expect(put.body).toMatchObject({ version: 7, rules: [{ id: "employees" }] });
  });

  it("shows a running rollout with its evidence, and aborts it", async () => {
    const calls = mockApi({
      ...routes,
      "GET /api/flags/new-checkout/rollout": {
        flag: "new-checkout",
        status: "RUNNING",
        stage: 1,
        startedAt: "2026-12-04T10:00:00Z",
        stageStartedAt: "2026-12-04T10:05:00Z",
        lastDecision: "stage 2: 412 of 1000 samples on the new variation, 1 min 10 s of 5 min 0 s",
        spec: {
          from: 0,
          to: 1,
          alpha: 0.05,
          stages: [
            { weight: 100, minDuration: "PT5M", minSamples: 1000 },
            { weight: 500, minDuration: "PT5M", minSamples: 1000 },
          ],
          guards: [{ metric: "error", higherIsWorse: true, tolerance: 0 }],
        },
        evidence: { error: { difference: 0.004, lower: -0.01, upper: 0.018, nNew: 412, nOld: 7810 } },
      },
      "POST /api/flags/new-checkout/rollout/abort": { status: "ABORTED" },
    });
    vi.spyOn(window, "confirm").mockReturnValue(true);
    render(<FlagPage flagKey="new-checkout" />);
    const stages = await screen.findByRole("list", { name: "stages" });
    expect(
      within(stages)
        .getAllByRole("listitem")
        .map((li) => li.textContent),
    ).toEqual(["1 %", "5 %", "100 %"]);
    expect(within(stages).getByText("5 %").getAttribute("aria-current")).toBe("step");
    expect(screen.getByLabelText("from -0.01 to +0.018")).toBeTruthy();
    expect(screen.getByText("412 / 7,810")).toBeTruthy();
    // The split is the guard's while it runs.
    expect(screen.getAllByLabelText("percent for true").at(-1)!.closest("fieldset")!.disabled).toBe(true);

    fireEvent.click(screen.getByText("Abort and roll back"));
    await waitFor(() => expect(calls.some((c) => c.url.endsWith("/rollout/abort"))).toBe(true));
  });

  it("warns when the sample ratio is off", async () => {
    mockApi({
      ...routes,
      "GET /api/flags/new-checkout/rollout": () => ({ status: 404, body: {} }),
      "GET /api/flags/new-checkout/results": {
        flag: "new-checkout",
        sinceVersion: 7,
        control: 0,
        alpha: 0.05,
        srm: {
          users: { "1": 1250, "0": 1000 },
          expectedShare: { "1": 0.5, "0": 0.5 },
          pValue: 1.4e-7,
          mismatch: true,
        },
        metrics: {},
      },
    });
    render(<FlagPage flagKey="new-checkout" />);
    expect((await screen.findByText(/Sample ratio mismatch/)).textContent).toContain("p = 1.4e-7");
  });
});
