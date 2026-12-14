# Design note: testing and the secure pipeline (Phase 4)

- **Status:** Accepted
- **Date:** 2026-12-14
- **Decision record:** [ADR 005](../adr/005-test-strategy-and-secure-pipeline.md) (test layers, tools, gates, SLAs)
- **Stories:** #76 to #88

## Goal

A pull request with a failing test, a coverage drop or a high or critical vulnerability cannot be
merged into `main`, and the before and after numbers for coverage and vulnerabilities are recorded.
Done when three throwaway PRs, one of each, are each blocked by a named check (#88).

## The pipeline

```mermaid
flowchart LR
    PR([Pull request]) --> lint[Lint<br/>Spotless check]
    PR --> secrets[Secret scan<br/>gitleaks]
    PR --> codeql[CodeQL<br/>Java, JavaScript]
    lint --> unit[Unit tests<br/>surefire]
    unit --> it[Integration tests<br/>failsafe, Testcontainers]
    unit --> deps[Dependency scan<br/>trivy on Boot jars and npm]
    it --> cov[Coverage gate<br/>jacoco:check per module]
    cov --> spec[OpenAPI spec check]
    secrets --> merge{All required<br/>checks green}
    codeql --> merge
    deps --> merge
    spec --> merge
    merge --> main([Merge to main])
```

| Job (required check name) | Runs | Fails when | Story |
|---|---|---|---|
| `Lint` | `./mvnw spotless:check` | An unused import, trailing whitespace or a missing final newline | #85 |
| `Unit tests` | `./mvnw verify -DskipITs`, uploads jars, `jacoco.exec` and reports | A `*Test` fails | #85 |
| `Integration tests` | `./mvnw verify -DskipUTs` (surefire skipped by a property), uploads `jacoco-it.exec` | A `*IT` fails | #85 |
| `Coverage gate` | Merges both exec files per module, `jacoco:report` and `jacoco:check` | A module's line or branch coverage is under its floor | #77, #85 |
| `Dependency scan` | `deploy/scripts/security-scan.sh deps`: its own `clean package`, then `trivy rootfs` on each Spring Boot jar and `trivy fs docs/portal` | HIGH or CRITICAL with a fixed version, not in `.trivyignore.yaml` or past its expiry | #82 |
| `Secret scan` | `deploy/scripts/security-scan.sh secrets`: `gitleaks git` over every commit | Any finding not allowed in `.gitleaks.toml` | #82 |
| `CodeQL` | `.github/workflows/codeql.yml` (`Analyze (java-kotlin)`, `Analyze (javascript-typescript)`), `security-extended` queries; the check is posted by code scanning | The PR adds an alert of high severity or above (the default protection rule); dismissed alerts don't count | #83 |

The OpenAPI spec check stays in the integration job: the `*ApiIT` classes regenerate the specs.
Building images, scanning them and pushing to GHCR are Phase 5 and join this pipeline then.

**Time budget:** 15 minutes from push to the last check. Today `./mvnw verify` takes about 6 minutes
on this laptop and 7 to 9 on a GitHub runner. Lint, secrets and CodeQL run alongside the build;
the integration job is the long pole.

**Branch protection:** `main` requires all seven checks, an up-to-date branch, linear history and
resolved conversations. "Build and test" is removed from the required list in the same change that
adds the new jobs, so no PR waits for a check that no longer runs.

### Decided while building (#85)

- **The integration job compiles again** instead of receiving the unit job's build. The jars it
  needs (other services and the simulators run from them) come to about 500 MB of the 560 MB of
  `target/`; compiling everything takes about a minute with the Maven cache. Same sources, same
  JDK, same bytes: the coverage gate's merged figures match a local `clean verify` to the
  hundredth, and JaCoCo reports no class mismatch.
- **What the jobs share:** the Maven cache (all six), and through artifacts the coverage data
  (`jacoco-unit.exec`, `jacoco-it.exec`) and the integration job's `target/classes`, which the
  coverage gate measures. The dependency scan still builds its own jars, as #82 decided: it runs
  alongside, off the critical path.
- **Surefire is skipped by `skipUTs`** (new, parent POM), failsafe by its own `skipITs`. `-DskipTests`
  skips both, but only since #86: failsafe 3.6 (from Spring Boot 4.2) stopped reading the
  `skipTests` property, so `skipITs` now defaults to `skipTests` in the parent POM. Each test job
  runs `verify` with `-Djacoco.haltOnFailure=false`: only the coverage gate fails on a floor, on merged data (`jacoco:merge@merge-ci`, then `report` and `check`
  by execution id; the merge is bound to no phase, so a local `verify` is unchanged).
- **Lint is Spotless 3.12.0** with three rules: unused imports, trailing whitespace, a final
  newline. The first run found two unused imports. `./mvnw spotless:apply` fixes what it reports.
- **Where each check lives:** the contract check in the unit job (the pact is written by a unit
  test), the OpenAPI spec check in the integration job (the `*ApiIT` classes write the specs).
- **Timing (PR #106):** 9 min 34 s from push to the last check, under the 15-minute budget. It is
  2.5 minutes longer than the single job, because unit and integration tests now run one after the
  other; in return a formatting slip fails in 16 s and a unit test in about 1.5 minutes, before the
  integration job starts.

## Coverage (#77, #78)

- `jacoco-maven-plugin` gets a `check` execution in the parent POM with `BUNDLE` rules for
  `LINE` and `BRANCH` `COVEREDRATIO`. Each module sets its floors as properties
  (`<jacoco.line.minimum>0.88</jacoco.line.minimum>`), so raising one is a one-line diff in that
  module's POM.
- Floors start one point under each module's lowest figure across four clean runs, rounded down
  (ADR 005 amendment). `deploy/scripts/coverage.sh` prints each module's figures next to its floors.
  #78 raises transfer-service (88% lines today) to at least 92% and simulator-support (75%) to at
  least 85%, then raises their floors.
- Excluded: `**/*Application.class`.
- What is not counted: code exercised only inside a container (a service jar started by another
  service's test). Each service's own tests have to cover it.

### Decided while building (#77)

- **Measure on a clean build.** JaCoCo appends to `target/jacoco.exec`, so a `verify` without
  `clean` counts earlier runs too. That hid a deleted test class until the build was cleaned. CI
  always starts clean; locally, run `./mvnw clean verify` before reading the figures.
- **A module that sets no floor fails.** The parent's defaults are 100%, so a new module must
  choose its floors on purpose.
- **Shown working:** deleting `FaultsAutoConfigurationTest` drops simulator-support to 64% lines
  and 59% branches, and `verify` fails with "lines covered ratio is 0.64, but expected minimum is
  0.73".
- **Keep the laptop awake for a full build.** One local run slept for 35 minutes inside
  `RailResilienceIT` and failed its 30-second wait. Wrap long local builds in `systemd-inhibit`
  and `gnome-session-inhibit`, as `load/run.sh` does.

## Contracts (#80)

Pact JVM, not Spring Cloud Contract as first planned: see ADR 005's #80 amendment.

```mermaid
flowchart LR
    subgraph transfer-service build
        T[AccountServicePactTest<br/>real AccountClient] --> M[Pact mock server]
        T --> P[pact JSON]
    end
    subgraph account-service build
        F[committed pact JSON] --> V[TransferServiceContractTest<br/>@WebMvcTest, services mocked]
    end
    P -. written to and committed as .-> F
    P --> CI{CI: file unchanged?}
```

- The contract covers what transfer-service calls: `GET /accounts/{id}` (owner 200; someone
  else's account and an unknown one both 403) and `POST /internal/postings` (a debit into
  clearing, the same debit again as a replay, a reversal, and the refusals it handles: 404
  `ACCOUNT_NOT_FOUND`, 409 `ACCOUNT_NOT_ACTIVE`, 422 `INSUFFICIENT_FUNDS` and
  `IDEMPOTENCY_KEY_REUSED`, each with its `code`).
- account-service verifies with the real controllers, validation, security rules and error
  rendering; the services are mocked per provider state, because the contract checks the API's
  shape, not the ledger, which its ITs cover.
- The existing ITs that run the real account-service jar stay. The contract catches an API change
  in account-service's own build, before anything else is built.

### Decided while building (#80)

- **Where the pact lives:** `services/account-service/src/test/resources/pacts/`, written there by
  transfer-service's surefire run (`pact.rootDir`, `pact.writer.overwrite`). account-service loads
  it from its test classpath. The file is byte-identical from run to run, so CI can compare it.
- **Tokens:** the pact says only "a bearer token" (`Bearer .+`). The provider test swaps in a real
  token signed by `TestSecurityConfiguration`'s key: transfer-service's service token for
  `/internal/**`, a customer token otherwise. The security rules run as in production.
- **Provider states** are plain sentences, shared by name; the provider test sets each up with
  Mockito. Two states that set up the same thing share one method.
- **Proof:** renaming `PostingResponse.replayed` in account-service failed its build with
  `Verifying a pact between transfer-service and account-service - the same debit sent again has a
  matching body ... Actual map is missing the following keys: replayed` (three interactions).
- How to add or change an interaction: `docs/runbooks/contract-tests.md`.

## WireMock (#79)

- `wiremock/wiremock` at a pinned tag starts as a plain container; transfer-service's MoMo and
  GhIPSS base URLs point at it (`/momo`, `/ghipss`). (Planned with the Testcontainers module;
  changed while building, see below.)
- Stubbed replies the simulators never give: malformed JSON, a missing `status`, an unknown status,
  a `200` whose body is a problem document, headers sent then a body that stalls past the 3 s time
  limit, a connection reset.
- Every case asserts the transfer's state afterwards (left `SENT` or `DEBITED` for the jobs, or
  reversed once) and that the wallet was debited at most once.

### Decided while building (#79)

- **No WireMock module or client.** `RailEdgeCasesIT` starts `wiremock/wiremock:3.13.2-3` as a
  `GenericContainer` and stubs it over the admin API: JSON in, counts out. Response templating
  echoes the request's `reference`, so a stub answers for whichever transfer the test created.
- **The jobs are slowed to an hour in that context**, and each test runs its step by hand
  (`dispatch`, `reconcileSent`, `checkBankTransfer`). Breakers are reset between tests, because a
  run of bad answers would otherwise open them for the next case.
- **What a rail's answer must hold to count**, fixed in `MomoClient` and `GhipssClient`:
  - an acceptance (2xx) must carry the rail's id and our reference, or it is no clear answer. The
    transfer stays DEBITED and the dispatch job sends it again with the same reference. Before,
    it became SENT with the rail reference `"null"`, which its real callback could never match;
  - a status answer must carry a status, and our reference if it names one. Before, a MoMo status
    without one threw a `NullPointerException` in reconciliation;
  - a 4xx is a refusal whatever its body. Before, an HTML or plain-text 4xx counted as "no
    answer", so the transfer was re-sent forever with its money held in clearing.
- Cases and outcomes:

  | Reply | Outcome |
  | --- | --- |
  | 2xx with JSON that can't be parsed | Retried 3 times, then left DEBITED; the resend completes it |
  | 2xx without the rail id, under another reference, or a 200 holding a problem | DEBITED, never reversed (the money may be out) |
  | Body that stalls after the headers | Abandoned at the time limit, DEBITED |
  | Connection reset | Retried 3 times, then left DEBITED |
  | 4xx with an unreadable body | REVERSED once, reason `MOMO_REFUSED` or `GHIPSS_REFUSED` |
  | Status: unknown value | SENT; reconciliation waits, then flags it `NO_RAIL_RESULT` |
  | Status: no status, unreadable, or reset | No answer: reconciliation WAITING, status job tries next round |

  Every case checks that the wallet and the clearing account moved once or not at all.

## Security scanning (#81 to #84)

- **Baseline first (#81).** One run of CodeQL, trivy on the built jars and gitleaks over the full
  history on `main` as it stands on the day, before any gate. Every finding becomes a row in
  `docs/security.md`, and the counts by severity are the "before" number in `docs/metrics.md`.
- **Then the gates (#82, #83),** then the fixes within their SLA (#84): critical 7 days, high 30,
  medium 90.
- `docs/security.md` columns: id (CVE, GHSA or rule), severity, module, found, status (open, fixed,
  accepted), fixed or accepted on, note (the upgrade, or the reason it is accepted and when it is
  reviewed).
- `deploy/scripts/security-scan.sh` runs Trivy and gitleaks the same way locally and in CI: it
  downloads the pinned versions, checks their SHA-256, then scans the built jars and the history.
  Reports go to `target/security/`.
- `.trivyignore.yaml` entries carry a `statement` (the reason) and an `expired_at` date, Trivy's own
  fields, so an acceptance can't outlive its review.
- Tool versions: trivy, gitleaks and the WireMock image are pinned in the workflow or test code,
  and downloaded binaries are checked against their published SHA-256. Actions are pinned to a major
  version as today, and Dependabot keeps them current.

### Decided while building (#82)

- **The dependency scan builds its own jars** (`clean package`, no tests, about 2 minutes) instead
  of waiting for the build job's. It runs alongside the build, so a PR waits no longer, and it
  doesn't need 400 MB of jars passed between jobs. #85 can revisit this when it splits the build.
- **Always scan a clean build.** Without `clean`, Spring Boot's repackaging kept the old nested
  library jars after a version change, so a scan would have reported libraries that were no longer
  in the build, or missed new ones.
- **The secret scan reads every commit, not just the PR's.** The whole history is about 1.5 MB
  and takes under a second, and it also catches a secret on a branch merged without the check.
- **The portal's tool has a `package.json` and lock file** in `docs/portal`, so `npm ci` checks
  its integrity and Dependabot can update it. `build.mjs` runs the installed copy instead of
  `npx -y`, which fetched whatever the registry served.
- **Two runs of Trivy per target:** one records every finding as JSON for `docs/security.md`, one
  applies the gate (high or critical, fixed version available, ignore file honoured).
- **Shown working, locally:** transfer-service rebuilt with the old lz4-java and snappy-java
  failed the scan on its 3 high findings; accepting them with `expired_at: 2027-01-13` passed;
  the same entries dated 2026-12-01 failed again. A throwaway clone with a private key and an API
  key committed failed the secret scan with both.

### Decided while building (#83)

- **The gate is GitHub's own "CodeQL" check,** posted by code scanning (GitHub Advanced Security)
  on every PR the workflow analyzes. With the default protection rule it fails when the PR adds an
  alert of high severity or above, and it honours dismissals, so a reviewed false positive doesn't
  block every later PR. A script failing on any high in the SARIF would do neither. The
  `Analyze (…)` jobs only analyze and upload; they fail on errors, not on alerts.
- **Java is compiled with Maven** (`build-mode: manual`, `clean test-compile`), so the analysis sees
  real types and dependencies. About 3.5 minutes, alongside the build. JavaScript needs no build.
- **Dismiss only after `main` is analyzed.** Alerts on `main` don't exist until the workflow has run
  there, so the CSRF false positive is dismissed (reason and comment through the API) right after
  the merge, and "CodeQL" becomes a required check after that.
- **Test code is analyzed too.** One baseline alert was in a test; it was fixed rather than
  excluded, because test helpers run on developers' machines and CI.

## Regression, UAT and evidence (#86, #87)

- **Regression suite:** a Newman collection in `regression/` (run in the pinned
  `postman/newman` image) against the docker-compose stack. Journeys: sign-up and OTP, KYC
  approval, wallet transfer, MoMo transfer, bank transfer with name enquiry, idempotent retry, the
  rate limit, the partner name enquiry. Runs on demand (`workflow_dispatch`) and on a `v*` tag.
  The one-time code comes from onboarding-service's console log, as in the existing ITs.
- **Decided while building (#86):**
  - Customers and the ADMIN **log in the way the web app does** (PKCE, the login form with its CSRF
    token, the code exchange), not with tokens signed by the test key as `load/run.sh` does. The
    login is part of every journey, so the suite checks it too. The ADMIN is created for the run
    (`PAYLINK_ADMIN_*`, random password).
  - **The one-time code** comes from onboarding-service's log, as planned. Newman cannot read files,
    so `regression/otp-reader.py` serves it on 127.0.0.1 for the run only.
  - **The stack runs from the jars, started by `regression/run.sh`**, like `load/run.sh`. There are
    no service images until Phase 5. Postgres, Redis and Kafka come from docker compose.
  - **Money in** goes through account-service's internal ledger API with transfer-service's
    client, because no customer-facing cash-in exists. It is a separate "Setup" folder, not
    presented as a journey.
  - **The rate limit** journey uses a second customer, so the bucket starts full and the test can
    check 9…0 and then 429 exactly. The first customer's journeys stay within ten transfer requests.
  - **The collection is generated** by `regression/build-collection.py`: its tests are JavaScript
    in JSON, painful to edit and review by hand. Both files are committed.
  - **Proof it catches a regression:** with transfer-service's protections off, the idempotent
    retry fails three assertions (the balance shows the double debit, GHS 305.00 for 315.00).
  - **In CI:** `regression.yml` runs on demand, on a `v*` tag, and on a PR that changes the suite.
    It is not a required check.
- **UAT:** `docs/uat/<version>.md`, scenarios in business words ("customer sends GHS 50 to a MoMo
  number and receives an SMS"), each with expected result, actual result and pass or fail, and a
  sign-off line for the person acting as the business user.
- **Release workflow:** on a `v*` tag, build, run everything, then attach the JUnit and JaCoCo
  reports, scan results (SARIF and tables), the Newman report and the newest k6 summary in
  `load/results/` to the GitHub Release.
- **Escaped defects:** label `found-after-merge` on bug issues; `docs/metrics.md` counts them per
  release.
- **Decided while building (#87):**
  - **One workflow, `release.yml`, publishes**, and only after "Build and test" (a full `clean
    verify`, every coverage floor), "Scans" and "Regression" pass, on a tag that is on `main` and
    has notes in `docs/releases/<tag>.md`. The regression workflow is called from it
    (`workflow_call`) instead of firing on the tag too, so a release can't publish without it.
  - **The release builds and tests again** rather than reusing the PR's CI run: the tagged commit is
    what is shown, and the evidence comes from one run.
  - **Escaped defects are counted from GitHub**, by `deploy/scripts/escaped-defects.sh`: issues
    labelled `found-after-merge` opened since the previous tag. The table goes into the notes.
  - **A dry run** (Run workflow, a version) does everything but publish and uploads the evidence
    and notes as an artifact, so the first release could be checked before its tag existed.
  - **UAT is a Markdown checklist** in business words, signed off in a PR before the tag. There is
    no app yet, so the scenarios are walked in Postman against the stack that
    `KEEP_RUNNING=1 regression/run.sh` leaves up.
  - **Evidence:** zips of the JUnit, JaCoCo, scan and regression reports, the newest `load/results/`
    run, and `SHA256SUMS`.

## Out of scope

- Image builds, image scanning and GHCR (Phase 5).
- Mutation testing (PIT). Worth a try once coverage is gated, to check the tests assert something.
- DAST (an OWASP ZAP scan against the running stack). Phase 10 if time allows.
- Playwright (Phase 8, with the web app) and Android tests (Phase 9).
- Performance regression gates in CI; k6 stays a manual, plugged-in run (Phase 3 retro).
