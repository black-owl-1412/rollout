# Rollout

**Rollout gives a new version to a growing share of users and takes it back on its own when the numbers show it is
hurting them.** It is a self-hosted feature flag server: applications check flags in memory through an SDK (Java or
Node), changes reach them in about 15 ms, and every change, made by a person or by the rollout guard, is in an
audit log.

## An example

A shop has a new checkout. It is faster, but it keeps a cart's lines in an array of 8, so carts of 9 items or more
fail: about 6 % of checkouts, on top of the 1 % that fail anyway when the payment provider times out.

Instead of switching everyone over, the team starts a **guarded rollout**: 1 % of users, then 5 %, 25 %, 50 % and
everyone, guarded by the checkout error rate. At each stage the guard compares the error rate of users on the new
checkout with that of users on the old one. In the [demo](#try-it), it moved everyone back 92 seconds into the first
stage:

![The new-checkout flag in the dashboard after the rollback: the 1 % stage is marked in red, with the guard's evidence: error worse on the new variation by +0.06, always-valid interval +0.00263 to +0.117, 284 samples on the new variation and 27,532 on the old](docs/images/rollback.png)

Variation 1 is the new checkout. After 284 checkouts on it, its error rate was 0.06 higher than the old one's (6 more
failed checkouts in every 100), and the always-valid interval for that difference lay entirely above 0, the
tolerated worsening, so the guard moved everyone back and wrote the evidence to the audit log. Apart from the staff
who were testing it, only the 1 % in the first stage ever got the new checkout. In three runs of the demo, the
rollback came after 87 to 93 seconds and 276 to 287 checkouts on the new code.

## Does the guard work? 200 simulated releases per row

Each simulated release: 100,000 users make 2,000,000 requests, and the old version fails 1 % of them. The real
bucketing decides who gets the new version and the real guard decides what happens, consulted every 1,000
requests as the server consults it every few seconds. Stages of 1 %, 5 %, 25 % and 50 %, each needing 5,000
requests on the new version before moving on.

Users who saw a bad release (median and 95th percentile of 200 runs):

| The new version fails | Rolled back | With the guard | Without a guard |
|---|---|---|---|
| 10 % of requests | every run, at the 1 % stage | 178, 248 | 100,000 |
| 5 % | every run, at the 1 % stage | 359, 520 | 100,000 |
| 3 % | every run, at the 1 % stage | 649, 798 | 100,000 |
| 2 % | every run (193 at the 1 % stage, 7 at 5 %) | 922, 1,029 | 100,000 |
| 1.5 % | 52.5 % of runs | 11,188, 100,000 | 100,000 |
| 1.25 % | 5.5 % of runs | 100,000, 100,000 | 100,000 |

And a sound release, one that fails 1 % of requests like the old one: in 1,000 runs, the guard rolled it back once.

What the numbers say:

- **A harm of one percentage point or more is always caught, almost always at the first stage**, which holds about
  1,000 users.
- **Small harms get through.** 5,000 requests on the new version are too few to tell 1.25 % from 1 %. A larger
  minimum per stage catches smaller harms and makes every rollout slower.
- **Why not a plain significance test?** The textbook z-test, checked as often, rolled back 68 of the 1,000 sound
  releases, more than the 5 % it was set for: every look is another chance of a false alarm. The guard uses a
  sequential test (mSPRT, Johari et al., 2022), whose intervals stay valid however often they are checked. The
  price is speed: the z-test would have stopped the release that fails 10 % after a median of 77 users, the guard
  after 178.
- **The first version of the guard was slower.** Its test was tuned for small harms only and needed 486 users for
  that same release. It now combines four tunings, from 5,000 samples down to 78
  ([why](docs/plan.md#what-changed-while-building-it)).

The runs are seeded: after `./mvnw -B package -DskipTests`, `java -cp bench/target/benchmarks.jar
dev.rollout.bench.RolloutSimulation` reproduces these numbers exactly (about a minute and a half on 8 cores). Full
output, with the other variants: [`bench/results/simulation.txt`](bench/results/simulation.txt).

## Fast where it matters

**Checking a flag** happens on every request, so it must cost next to nothing. JMH, one thread, on a laptop
(8 cores, WSL2):

| Flag | Time per check |
|---|---|
| On, one variation for everyone | 14 ns |
| 10 % of users, chosen by a hash of their key | 0.12 µs |
| Four rules (country and plan, email domain, app version, a segment), then the 10 % | 0.76 µs |
| The 10 % flag through the Java SDK, which also records the user's exposure | 0.15 µs |

Repeated runs on this laptop differ by up to a third; the output is in
[`bench/results/jmh.txt`](bench/results/jmh.txt). The four-rule flag took 1.86 µs in the first run, before segment
members were indexed and the versions written in rules parsed once.

**A change reaching the applications.** 50 Java SDK clients connected to the Compose demo while its shop was
running; a flag changed 200 times through the admin API; timed from just before the request until each client had
the new version:

| | Median | 95th pct | 99th pct | Max |
|---|---|---|---|---|
| A client has the change | 14.9 ms | 19.4 ms | 22.0 ms | 25.8 ms |
| Every client has it | 15.3 ms | 20.2 ms | 22.6 ms | 25.8 ms |

Raw results: [`bench/results/`](bench/results).

## Try it

```bash
docker compose up --build
```

Open **http://localhost:8080** when it is up and sign in with the token `demo-admin-token-not-secret` and any name
(it goes in the audit log). Compose starts PostgreSQL and the server, which also serves the dashboard; applies the
flag files in [`examples/flags`](examples/flags); and starts a simulated shop that sends 3,000 searches a second
through the Java SDK.

1. **new-checkout** is off. Turn it on: staff (users in the `staff` segment) get the new checkout, everyone else
   keeps the old one.
2. Open **new-checkout** and start a guarded rollout from `false` to `true` with the defaults. Within about a minute
   and a half the guard rolls it back: the evidence is on the page and the reason in the flag's history.
3. **search-ranking** is an A/B test. Its results show the learned ranking converting about one point more than
   the classic one, with an interval you may check as often as you like, and the sample ratio check:

   ![The search-ranking results in the dashboard: users split 25,066 and 24,934; conversion 0.0991 on classic and 0.1098 on learned; learned minus classic +0.0107, always-valid interval +0.0080 to +0.0133](docs/images/results.png)

`docker compose logs -f shop` shows the shop's traffic and error rates as the flags change. Needs Docker. Running,
the demo uses about 400 MB of memory; the first build takes a few minutes, mostly downloading dependencies.

## How it works

```mermaid
flowchart LR
    People["Dashboard<br/>CLI (flag files)"] -->|"admin API<br/>compare-and-set"| Server
    subgraph Server["Rollout server (one or more)"]
        Admin["Flags, segments,<br/>audit log"]
        Guard["Rollout guard<br/>(every 5 s)"]
        Stream["Change stream<br/>(server-sent events)"]
    end
    Server <-->|"writes, LISTEN/NOTIFY"| PG[("PostgreSQL")]
    Stream -->|"flag changes"| SDK["Application + SDK<br/>evaluates in memory"]
    SDK -->|"metric sums every 5 s"| Server
    Guard -->|"advance or roll back:<br/>an ordinary, audited flag change"| Admin
```

- **The same answer everywhere.** A user's bucket is MurmurHash3 of `flag.salt.userKey`, out of 10,000. The Java and
  Node SDKs (and the dashboard's "who gets what" panel, which runs the Node SDK's code) pass the same test files:
  12 hashes, 18 buckets and 30 evaluations computed by an independent Python implementation, itself checked
  against MurmurHash3's published reference values, and [54 hand-written cases](spec/cases.json), one per rule.
  Writing the second SDK found places where the two would have disagreed (a number such as 42.0 used for
  bucketing, versions too large for a `long`, `in` on objects); the rules now say what happens and the cases check
  it.
- **SDKs never wait on the network.** They download the flags once, evaluate in memory and receive changes over
  server-sent events. When the server is down they keep the last flags, can start from a copy on disk, and
  reconnect with backoff.
- **Changes go through PostgreSQL.** Every write is compare-and-set on a version, so two people cannot overwrite each
  other (the second gets a 409), and the audit entry is written in the same transaction. On commit, NOTIFY tells
  every server instance, which streams the change to its SDKs; an instance that loses its listening connection
  sends its SDKs everything again when it reconnects.
- **Metrics are sums, not events.** Every 5 seconds an SDK sends count, sum and sum of squares per flag version,
  variation and metric (all a comparison of means needs) instead of one event per request. Users are counted once
  per flag split as exposures.
- **The guard is a controller.** Every few seconds each running rollout is checked by one server instance (a row
  lock with SKIP LOCKED). Each move is an ordinary flag change, audited with its evidence and streamed. The
  false-rollback budget α (5 % by default) is split over every stage and guard metric. While a rollout runs,
  people cannot move its split by hand; they can abort it.
- **Experiment results** use the same always-valid intervals, with a sample ratio check: if users are not split as
  configured, the dashboard warns, above the numbers, that they cannot be trusted.

The design, the milestones and what changed while building are in [`docs/plan.md`](docs/plan.md).

## Flags as code

Flags can live in YAML files in a git repository. A file holds the same documents as the admin API:

```yaml
segments:
  staff:
    rules:
      - clauses:
          - { attribute: email, op: endsWith, values: ["@shop.example"] }

flags:
  new-checkout:
    variations: [false, true]
    offVariation: 0
    rules:
      - id: staff
        clauses: [{ op: segmentMatch, values: [staff] }]
        serve: { variation: 1 }
```

```bash
export ROLLOUT_URL=http://localhost:8080 ROLLOUT_ADMIN_TOKEN=...
java -jar cli/target/rollout-cli-*-exec.jar plan  examples/flags    # what would change, field by field
java -jar cli/target/rollout-cli-*-exec.jar apply examples/flags --actor "git $(git rev-parse --short HEAD)"
```

In CI, run `plan` on pull requests and `apply` on the main branch: the audit log then names the commit behind each
change. Some rules worth knowing:

- **The files manage the fields they contain.** A field left out keeps its value on the server, or for a new flag its
  default (off, serving the off variation). Leave `on` out and the dashboard's kill switch stays in charge; leave
  `fallthrough` out of flags the guard rolls out, as you would leave `replicas` out of a Kubernetes manifest that an
  autoscaler manages.
- **Writes are compare-and-set** against the versions read for the plan, so a change made in the dashboard in the
  meantime is refused, never overwritten. `apply` stops at the first refusal; running it again is safe.
- **The files are checked strictly** before anything is sent: a misspelt field (`fallthru`) is an error with its
  path, and `yes`, `no`, `on` and `off` stay strings (in YAML 1.1 they are booleans, and the country code `NO`
  would silently become `false`).
- Flags on the server that the files do not mention are left alone, unless `--prune` is given.

## Using the SDKs

Java (`sdk-java`):

```java
RolloutClient flags = RolloutClient.builder("http://rollout:8080", sdkKey)
        .cacheFile(Path.of("flags.json"))   // start from the last flags if the server is down
        .build();

Context user = new Context("user-42", Map.of("country", "FR", "plan", "plus"));
Evaluation checkout = flags.evaluate("new-checkout", user, false);
boolean useNewCheckout = Boolean.TRUE.equals(checkout.value());
// ...
flags.track(checkout, "error", failed ? 1 : 0);   // the guard compares this metric between variations
```

Node (`sdk-js`, for servers):

```ts
const flags = await RolloutClient.start({ serverUrl: "http://rollout:8080", sdkKey });
const checkout = flags.evaluate("new-checkout", { key: "user-42", attributes: { country: "FR" } }, false);
flags.track(checkout, "error", failed ? 1 : 0);
```

`evaluate` never throws and never waits for the network. Its result says why: off, targeted, which rule matched,
or the user's bucket in a percentage split.

## What's in the repository

| Folder | What it is |
|---|---|
| [`core/`](core) | Flag model, evaluator, bucketing and validation (Java) |
| [`stats/`](stats) | The sequential test, the z-test, the sample ratio check and the guard's decision rule; no dependencies |
| [`server/`](server) | Spring Boot server: admin API, audit log, SDK change stream, metric intake, rollout guard, experiment results |
| [`sdk-java/`](sdk-java), [`sdk-js/`](sdk-js) | The SDKs |
| [`spec/`](spec) | The test files both SDKs must pass, and the Python generator of the computed ones |
| [`dashboard/`](dashboard) | React dashboard |
| [`cli/`](cli) | Flags as code: `plan` and `apply` for YAML files |
| [`bench/`](bench) | The measurements above: the simulation, the JMH benchmarks and the propagation test, with their results |
| [`demo/`](demo), [`examples/flags/`](examples/flags) | The demo's shop and its flag files |

## Tests and CI

- **Java** (`./mvnw -B verify`, Java 21): 80 tests (core 19, stats 21, Java SDK 10, CLI 9, server 18, simulation
  3). The server's run over HTTP against PostgreSQL in Docker (Testcontainers), including killing the server's
  database connection, the flag files applied against the real API, and guarded rollouts end to end with the real
  SDK: a bad release rolled back at the first stage, a sound one taken to 100 %.
- **Node**: 70 tests for the SDK, including the shared files; 12 for the dashboard, 8 of which render its pages
  against a mocked API.
- [`.github/workflows/ci.yml`](.github/workflows/ci.yml) runs all of them, the formatting checks and the image build
  on every push. It has not run yet, because the repository has not been pushed; the same commands pass locally.

## Limits

- **Requests are not independent.** The guard counts each request as a sample, but one user's requests tend to
  succeed or fail together, so the real uncertainty is larger than the one computed. The simulation draws requests
  independently and cannot show this.
- **Exposures are counted per SDK instance.** Each remembers the last 50,000 users of each flag. A user seen by two
  instances, or again after being forgotten, is counted twice: the user counts are then too high, and the sample
  ratio check, which assumes each user is counted once, too sensitive.
- **The guard moves only the fallthrough** (users that no target or rule matched), from one variation to another.
- **The SDK key can report metrics**, so whoever holds it could skew a rollout's evidence. It is a server-side
  secret: there is no browser SDK, and the Node SDK is for servers.
- **Regular expressions in rules** run as Java regexes in one SDK and JavaScript ones in the other; only the syntax
  they share gives the same answer in both.
- **One admin token, and names are declared, not checked**: the audit log records who people say they are. A real
  deployment would put the admin API behind its sign-in.
- **Measured on one laptop** (8 cores, WSL2, Docker Desktop). The propagation times include Docker's port
  forwarding.

## Licence

MIT: see [LICENSE](LICENSE).
