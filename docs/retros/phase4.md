# Retro: Phase 4, testing and secure CI/CD

- **Dates:** 2026-12-14 to 2026-12-15 (planned weeks 10 to 11)
- **Delivered:** 13 of 13 stories (#76 to #88) through PRs #89, #92 to #95, #98, #99, #104 to
  #107 and #112 to #114, each with CI green. The gate demo used three throwaway PRs (#109 to #111),
  closed unmerged. The phase ends with the first release,
  [v0.4.0](https://github.com/mawusikpodo/paylink-gh/releases/tag/v0.4.0): UAT signed off (12 of 12
  scenarios pass), published by `release.yml` with its evidence attached. #73 is still carried over
  from Phase 3.

## Goal and result

| Phase 4 goal | Result | Evidence |
| --- | --- | --- |
| Gate: a PR with a failing test, a coverage drop or a critical CVE cannot be merged | Met: one throwaway PR of each, each blocked by its named required check, all closed unmerged | #109 (Unit tests), #110 (Coverage gate), #111 (Dependency scan); `docs/metrics.md` |
| Coverage measured, enforced and raised | Met: 91.59 / 78.77% lines / branches before, 94.48 / 83.54% after; a floor per module, only ever raised | JaCoCo `check` per module, `deploy/scripts/coverage.sh`, ADR 005 |
| Vulnerabilities found and fixed, then gated | Met: 3 high at the baseline, fixed the same day; 0 findings of any severity on `main` since | `docs/security.md`, Trivy reports in CI, `.trivyignore.yaml` (empty) |
| No secrets in the history, and none added | Met: gitleaks over every commit, 6 false positives allowed narrowly; GitHub secret scanning 0 | Secret scan check, `.gitleaks.toml` |
| Static analysis | Met: CodeQL (`security-extended`) on Java and JavaScript; 2 alerts fixed, 1 false positive dismissed with its reason | CodeQL check |
| Rail edge cases the simulators can't produce | Met: 14 cases against WireMock; found 3 real bugs | `RailEdgeCasesIT`, #100 to #102 |
| The service-to-service contract can't break silently | Met: Pact between transfer-service and account-service; renaming a field fails the provider's build | `AccountServicePactTest`, `TransferServiceContractTest`, runbook `contract-tests.md` |
| One check per gate, under 15 minutes | Met: seven required checks; 9 min 34 s from push to last check | `ci.yml`, `docs/metrics.md` |
| The main journeys checked end to end before a release | Met: 9 journeys through the gateway with real logins, in under a minute | `regression/`, runbook `regression.md` |
| Every release carries its evidence and a business sign-off | Met: v0.4.0 published only after a rebuild, scans and the regression suite passed; test, coverage, scan, regression and k6 reports attached with checksums; UAT signed off; 6 escaped defects counted, all fixed | [v0.4.0](https://github.com/mawusikpodo/paylink-gh/releases/tag/v0.4.0), `docs/uat/v0.4.0.md`, runbook `release.md` |

563 tests in the build at the end of the phase (295 unit, 268 integration), up from 489 at the end
of Phase 3, plus the regression suite's 73 assertions. Required on `main`: Lint, Unit tests,
Integration tests, Coverage gate, Dependency scan, Secret scan, CodeQL.

## What went well

- **New kinds of tests found old bugs.** Six escaped defects were found and labelled
  `found-after-merge` (#90, #100 to #103, #108), none of them by a customer. WireMock found three
  ways a rail could mislead transfer-service (#100 to #102). Unit tests for coverage found
  `RailGuard` leaking an exception when a caller was interrupted (#103). The regression suite's
  first CI run found that `-DskipTests` had stopped skipping integration tests (#108).
- **The gates were proven, not assumed.** Each scan gate was shown failing on a throwaway PR before
  it became required (#96), and #88 did the same for tests, coverage and CVEs. The coverage demo
  showed why both floors matter: the untested class kept lines above the floor, and the branch
  floor caught it.
- **Floors set at today's numbers, then raised.** Setting each module's floor one point under its
  lowest recent run (ADR 005, #77) made the gate pass on day one. #78 and #79 then raised
  transfer-service from 88 to 94.59% lines without a single red build on `main`.
- **Vulnerabilities fixed the day they were found.** The baseline's three high findings came from
  libraries kafka-clients pulls in. Pinning the newest patch of each, with a test that compresses
  through each codec, took them to zero before the scan gate went in.
- **Measuring before deciding.** Splitting CI was tried locally first. That showed integration tests
  couldn't run as bare goals, and that compiling again was faster than passing 500 MB of jars
  between jobs. The timings went into `docs/metrics.md` against the 15-minute budget.
- **Phase 3's actions held.** Every tool and image the scripts pull is pinned (Trivy and gitleaks
  with checksums, Newman, WireMock). Floors were set at the measured numbers. Every story had its
  "decided while building" section.

## What was hard

- **Tools that moved under the plan.**
  - Spring Cloud Contract left the Spring Cloud release train, so ADR 005's choice wasn't in the
    BOM. Pact replaced it, and the ADR records the change.
  - Failsafe 3.6, which came with Spring Boot 4.2, quietly stopped honouring `-DskipTests` (#108).
  - WireMock's Testcontainers module and Java client would have fought Boot's dependency versions,
    so WireMock runs as a plain container stubbed over its admin API.
- **Coverage figures that differ between runs.** Timing-dependent paths moved figures by up to
  0.8 points from one run to the next. Floors therefore sit one point under the lowest of four
  clean runs, and are measured only after `clean verify`.
- **CI from outside, again.** Maven Central refused a CodeQL build's download once. A rerun passed;
  the cache from Phase 3 keeps such failures rare.
- **Required checks have to change with the workflow.** Renaming the CI job meant changing branch
  protection in the same step as the merge. Otherwise every open PR would wait for a check that no
  longer runs.
- **Maven Central throttling, on the release path too.** The v0.4.0 dry run's regression job got
  HTTP 429 fetching a plugin, while three jobs downloaded at once; a re-run of that job passed. The
  release didn't publish meanwhile, which is the point of making it wait for every job.
- **Trivy's own supply chain.** Trivy had a compromised release in March 2026. The scripts
  download a pinned, immutable release and check its SHA-256 before running it.

## Deliberately left for later

- Image builds, image scanning and GHCR come in Phase 5 with the deployments. Today's scans cover
  the jars and the portal's npm lock.
- Mutation testing (PIT), to check the tests assert something and don't just run code.
- DAST (OWASP ZAP) against the running stack.
- Performance regression gates in CI. k6 stays a manual run, plugged in.
- "Enforce for admins" is off on `main`, so an admin could still merge past a red check.
- #73 (parallel rail dispatch), from Phase 3.

## Changes for Phase 5

- Scan the container images as well as the jars as soon as Phase 5 builds them, with the same
  rule: fail on HIGH or CRITICAL with a fix.
- Run the regression suite against the first deployed environment, not just the local stack. It
  takes URLs from its environment file, so only `run.sh`'s start-up part is local.
- When a tool's behaviour matters to a gate (a skip flag, a severity, a threshold), test the gate
  with a throwaway PR when it changes, as #88 did.
- Turn on "enforce for admins": the release workflow needs no bypass, so nothing does.
- Cut a release at the end of each phase, through `docs/runbooks/release.md`, with its UAT.

## Your notes

### Interview questions on Phase 4

Claude drafted these answers from the code, ADR 005, the design note and the CI runs. Check each
one, and rewrite it in your own words once you can say it without looking.

**1. What stops a bad change reaching `main`?**
Branch protection requires seven checks to pass, each a separate CI job, so a red check names what
broke:
- Lint (unused imports, whitespace);
- Unit tests;
- Integration tests (real Postgres, Kafka and Redis in containers, real neighbouring services
  from their jars);
- the Coverage gate (a line and a branch floor per module);
- the Dependency scan (Trivy fails on a high or critical vulnerability with a fix);
- the Secret scan (gitleaks over every commit);
- CodeQL.

Changes arrive only through PRs with a linear history. I proved it with three throwaway PRs: a
failing test, a coverage drop and a critical CVE. Each was blocked by its check.

**2. How did you pick the coverage thresholds, and why not 80% everywhere?**
A single number is either too low for the core services or too high for the thin ones. Each module's
floor sits one point under its lowest figure across four clean runs, for lines and for branches. So
the gate passed on day one, and any drop fails. Floors only go up. I raised transfer-service, the
riskiest module, from 88 to 94.6% lines by testing its refusal and recovery paths, which found a
real bug. Branch floors matter: in the demo, an untested class kept line coverage above its floor
and the branch floor caught it.

**3. What do you do when the dependency scan finds a vulnerability?**
First, where does it come from, and is it reachable? The baseline's three high findings were
compression libraries that kafka-clients pulls in, and we don't enable Kafka compression. So the
risk was low, but they were fixable. I pinned the newest patch of each in the parent POM, added a
test that compresses through each codec so the pin can't break Kafka, and rescanned to zero. If
there's no fix, the finding can be accepted in `.trivyignore.yaml` with a reason and an expiry
date, after which it fails again. The targets are critical in 7 days, high in 30, medium in 90.

**4. Why contract tests when you already have integration tests against the real service?**
The integration tests run transfer-service against today's account-service jar. They can't stop
someone changing account-service in a way that breaks the next transfer-service. The Pact contract
records exactly what transfer-service sends and relies on, from transfer-service's tests.
account-service's own build checks it can still honour every interaction. Renaming one response
field fails account-service's build, naming the three interactions that use it, before anything is
deployed.

**5. What is WireMock for, if you have simulators?**
The simulators behave like well-built rails: they fail in the ways I programmed (errors, timeouts,
duplicate callbacks). Real rails also misbehave in ways nobody designs: a success with a missing
field, a body that isn't JSON, a connection reset halfway through, an answer that stalls after the
headers. WireMock produces those exact bytes. It found three bugs: an acceptance without the rail's
id was taken as sent; a refusal with an unreadable body was sent again forever; a status reply
without a status crashed reconciliation.

**6. What does the regression suite add over the unit and integration tests?**
It runs the journeys a customer, an admin and a partner actually take, through the gateway, against
the whole stack:
- sign-up with the one-time code;
- KYC and approval;
- wallet, MoMo and bank transfers;
- an idempotent retry;
- the rate limit;
- a partner's name enquiry.

Logins go through the real PKCE flow. It checks balances, not just status codes, so a double debit
shows up as the wrong balance; with the protections switched off, it does. It runs before every
release tag and takes under a minute.

**7. What is an escaped defect, and how do you track them?**
A bug that got past the tests into `main`. Each one gets the `found-after-merge` label, so they can
be counted per release. Phase 4 found six, all in earlier work and none by a user: three in the
rail clients (found by WireMock), one in `RailGuard`, a flaky test, and a build flag that had
stopped working. Each was fixed with a test that would have caught it.

### My own reflections

- What was new to me:
- What I'd explain differently:
- What felt slow or unclear:
- One habit to keep, one to drop:
