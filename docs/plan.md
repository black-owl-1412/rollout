# Rollout: a self-hosted feature flag and A/B rollout engine

## What it does
Teams ship code "dark" behind flags, then turn features on for a percentage of users, for chosen
segments, or as an A/B experiment, without a redeploy. Rollout is the server those flags live on, the SDKs
that evaluate them inside the application, and a dashboard to change them.

## What makes it more than a toggle service
1. **Identical bucketing everywhere.** A user's bucket is MurmurHash3 of `flag.salt.userKey`, in basis points
   (0–9999). Every SDK must return the same variation for the same user. A shared file of test vectors
   (`spec/vectors.json`) is run by the test suite of every SDK.
2. **Guarded rollouts.** A rollout advances 1 % → 5 % → 25 % → 50 % → 100 % on its own, but only while the
   metrics for users with the new feature (error rate, latency) are not worse than for those without. That is
   decided by a statistical test, not a threshold eyeballed on a chart. When the test fails, the flag is
   rolled back automatically and the decision is written to the audit log.
3. **Experiment statistics that survive peeking.** A/B results use always-valid (sequential) confidence
   intervals, so looking at the dashboard every hour does not inflate false positives. A sample-ratio-mismatch
   (chi-square) check flags broken assignment before anyone reads the result.
4. **Local evaluation with streaming updates.** SDKs download the flag set once, evaluate in memory (no network
   call per check), and receive changes by server-sent events. If the server is down, they keep the last
   good config.
5. **Flags as code.** Flags can also be defined in YAML in a git repository and synced (GitOps), with every change
   audited.

## Measured, not claimed
- Evaluation latency (an in-memory check should take well under a microsecond), measured.
- Propagation: time from a change in the dashboard to every connected SDK, measured.
- A simulation: a release with a planted bug rolled out with and without guarding. Report how many users saw the
  bug in each case.

## Plan
| # | Milestone | Done when |
|---|---|---|
| 1 | `core`: flag model, rules, segments, MurmurHash3 bucketing, evaluator | tests plus shared test vectors pass |
| 2 | `stats`: two-proportion test, sequential (always-valid) intervals, SRM check | checked against known values and by simulation (false-positive rate under peeking) |
| 3 | `server`: Spring Boot, Postgres, REST API for flags, audit log, SSE stream | integration tests with Testcontainers |
| 4 | Java SDK + TypeScript SDK: local evaluation, SSE updates, fallback to last config | both pass `spec/vectors.json` |
| 5 | Guarded rollout controller: metric ingestion, stage advance and automatic rollback | simulation test with a planted bad release |
| 6 | Dashboard (React): flags, targeting, rollout progress, experiment results | component tests |
| 7 | Flags as code (YAML + git sync), Docker Compose demo, CI, README with measured numbers | `docker compose up` shows it all |

Stack: Java 21 and Spring Boot (server, Java SDK), TypeScript (SDK, dashboard), Postgres, Docker. All local
and free.

## What changed while building it
- **The simulation uses generated traffic, not twin's payment service.** Replaying real services would have made
  one run take minutes; generated traffic (100,000 users, 2,000,000 requests per run) runs 200 times per scenario
  in about a minute, from fixed seeds. The demo's shop keeps a planted bug of the kind first intended.
- **The guard's test changed after the simulation.** It first used one τ², tuned for each stage's minimum sample
  size. The simulation showed it caught a release failing 10 % of requests only after a median of 486 users had
  seen it, many more than needed. It now averages four τ² (still a valid always-valid test) and stops the same
  release after 178.
- **Evaluation latency was measured before it was claimed.** A flag with four rules took 1.86 µs at first;
  indexing segment members and parsing the versions written in rules once brought it to 0.76 µs.
- **Flags as code is a CLI (plan, apply) run by CI**, not a server that polls a git repository. The files manage
  the fields they contain, so the dashboard's kill switch and the rollout guard keep working on flags that are
  defined in git.
