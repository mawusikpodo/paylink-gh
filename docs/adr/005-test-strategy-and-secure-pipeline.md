# ADR 005: Test strategy and the secure pipeline

- **Status:** Accepted
- **Date:** 2026-12-14
- **Design note:** [phase4-pipeline.md](../design/phase4-pipeline.md)

## Context

After Phase 3 the build has 489 tests (235 unit, 254 integration) and one CI check, "Build and
test", which runs `./mvnw verify` and compares the generated OpenAPI specs with `docs/api`. Nothing
fails the build when coverage drops, when a dependency has a known vulnerability, when a secret is
committed, or when account-service changes an API that transfer-service relies on. Line coverage
ranges from 99% (ghipss-simulator) to 88% (transfer-service) and 75% (simulator-support, own tests
only).

Integration tests already run against real infrastructure: Postgres, Redis and Kafka in
Testcontainers, and the services and rail simulators as real jars in containers. That catches what
mocks hide, but two gaps remain. The simulators only fail in the ways they were written to fail, and
a service tested against the real jar of another only finds a broken API when both are built
together.

Phase 4's gate: **a PR with a failing test, a coverage drop or a critical vulnerability cannot be
merged.**

## Decision

1. **Five test layers, each with one job.**

   | Layer | Tools | Owns | Runs in |
   |---|---|---|---|
   | Unit | JUnit 5, AssertJ, Mockito | Rules: ledger, state machine, validation, parsing | surefire (`*Test`) |
   | Slice | `@WebMvcTest`, `@DataJpaTest` on Postgres | Controllers, JSON, security rules, repositories | surefire / failsafe |
   | Integration | Testcontainers: Postgres, Redis, Kafka, real service and simulator jars, WireMock for rails | A service with real infrastructure and real neighbours | failsafe (`*IT`) |
   | Contract | Pact JVM (amended by #80; was Spring Cloud Contract) | transfer-service ↔ account-service API | both services' builds |
   | End to end | Newman regression suite; k6 smoke; Playwright from Phase 8 | Main journeys through the gateway | on demand and before a release tag |

   No mocked database or broker in an integration test (unchanged from CLAUDE.md).
2. **WireMock only for replies the simulators can't give**, run as a container
   (`wiremock/wiremock`, pinned) as a plain Testcontainers container (amended by #79, below): malformed JSON, missing fields,
   unknown statuses, a body that stalls after the headers, a reset connection. A container keeps
   WireMock's Jetty off the services' classpath, where it would fight Spring Boot's dependency
   versions and the enforcer's convergence rule. Tests against the real simulator jars stay.
3. **Spring Cloud Contract for transfer-service → account-service** (replaced by Pact JVM, see the
   #80 amendment below). Contracts live in
   account-service (`src/test/resources/contracts/`), written from what transfer-service calls. The
   account-service build generates tests from them and fails when it breaks one; it also publishes a
   stubs jar that transfer-service's client tests run against. It is in the Spring Cloud 2026.0
   release train already in the parent POM, and both services are in this repo, so there is no
   broker to run.
4. **Coverage gate per module, at today's numbers.** JaCoCo's `check` goal runs in `verify` with a
   minimum per module for line and branch coverage, set at the module's lowest recent figure rounded
   down to a whole percent, less one point (amended by #77, below). The gate stops a drop; it does
   not demand a jump. A minimum may only go up,
   except through a change to this ADR. Unit and integration runs already write to one
   `jacoco.exec` (failsafe uses the same agent); code that runs only inside another service's
   container is not counted. Exclusions: generated code and `*Application` classes, nothing else
   without a comment saying why.
5. **CodeQL for static analysis.** Free for a public repository, results in GitHub's security tab,
   no external account or token. It runs on PRs and weekly on `main`, for Java and for the
   JavaScript in `docs/portal`.
6. **Trivy for dependencies, on what ships.** After the build, `trivy rootfs` scans each service's
   Spring Boot jar, so the versions checked are the ones packaged, after BOMs and overrides. `trivy
   fs` covers `docs/portal`'s npm lock file. The same tool scans images in Phase 5. The binary is
   downloaded at a pinned version and its checksum checked, rather than pulled through a third-party
   action.
7. **gitleaks for secrets**, over the whole history on every PR and every push to `main` (about
   1.5 MB, under a second; changed from "the PR's commits" by #82). Pinned binary, checksum checked. Test fixtures that look like secrets go in
   `.gitleaks.toml` with a reason.
8. **What fails the build:** a HIGH or CRITICAL dependency finding that has a fixed version, a HIGH
   or CRITICAL CodeQL alert, and any gitleaks finding. Findings with no fix yet do not fail the build
   but are logged. An accepted finding is listed in `.trivyignore.yaml` with its reason and an expiry
   date, and in `docs/security.md`; when the date passes, the build fails again.
9. **Vulnerability SLAs**, from the day a finding is first seen: critical 7 days, high 30 days,
   medium 90 days, low at the next dependency update. Each finding is a row in `docs/security.md`
   (id, severity, module, found, fixed or accepted, reason). No fix available: mitigate if the code
   path is reachable, accept until a fix ships, and review on the expiry date.
10. **Dependabot** opens weekly update PRs for Maven, GitHub Actions and npm, grouped by ecosystem
    (minor and patch together) so a week brings a handful of PRs, not dozens. Security updates come
    as soon as they are published.
11. **The pipeline runs as separate jobs, each a required check on `main`:** lint, unit tests,
    integration tests, coverage gate, dependency scan, secret scan and CodeQL. Fast checks fail
    first, and a red check says what broke. Lint is Spotless, limited to unused imports, trailing
    whitespace and a final newline, so it reformats nothing that exists. The whole pipeline stays
    under 15 minutes on GitHub's runners.
12. **Evidence per release.** A `v*` tag runs the regression suite and attaches the JUnit and
    JaCoCo reports, scan results, regression report and latest k6 summary to the GitHub Release.
    Each release has a UAT checklist of business scenarios, signed off by someone acting as the
    business user. Bugs found after merge carry the `found-after-merge` label, counted per release.

## Alternatives considered

- **SonarCloud instead of CodeQL.** It adds a coverage and code-smell dashboard, but needs an
  external account and a token in CI, and its free plan's quality gate mostly repeats what JaCoCo
  and CodeQL already check. Not now.
- **OWASP Dependency-Check instead of Trivy.** Mature for Maven, but it needs an NVD API key, its
  first run downloads the whole NVD feed (minutes, and rate-limited without a key), and it reports
  more false matches from CPE names. Trivy matches by package coordinates against the GitHub
  advisory database and is also the Phase 5 image scanner: one tool, one ignore file.
- **Trivy on the POMs (`trivy fs .`) instead of the built jars.** It has to resolve parents and
  BOMs from Maven Central itself and can disagree with what Maven packaged. Scanning the jars checks
  exactly what would run.
- **Pact instead of Spring Cloud Contract.** Pact is the better choice across teams and languages,
  with a broker and consumer-owned contracts. Here both sides are Spring in one repo, and the
  Android and web clients use OpenAPI-generated types (Phases 8 and 9) instead. Revisit if a
  non-Spring service appears. (Revisited by #80: chosen after Spring Cloud Contract left the train.)
- **A coverage target of 80% across the project.** Every module but simulator-support is already
  above it, so it would allow a drop of up to 20 points unnoticed. Per-module floors near today's
  figures catch a drop of one to two points.
- **Mocking the rail clients' HTTP layer in-process (MockRestServiceServer).** Faster, but it skips
  the real HTTP client, its timeouts and Resilience4j's time limiter, which are exactly what the
  edge cases test.
- **Google Java Format or Palantir through Spotless.** A one-time reformat of every file buries
  history in a large diff for little gain on a codebase that is already consistent.
- **Error Prone.** Catches real bugs at compile time, but on JDK 21 it needs `--add-exports` flags
  in `.mvn/jvm.config` and slows every compile. CodeQL covers most of the same ground; revisit if
  CodeQL misses something it would have caught.

## Consequences

- Seven required checks instead of one. A PR shows which gate failed without opening a log.
- Coverage can't fall without someone editing a number in a POM, which shows in review.
- account-service can no longer change a response transfer-service reads without failing its own
  build first; the contracts must be updated with transfer-service's client in the same PR.
- Dependabot adds a few PRs a week to review and merge.
- Each Spring Boot jar is scanned after the build, so the dependency scan job depends on the build
  and can't run first. The secret scan and CodeQL can.
- Unfixable findings sit in `.trivyignore.yaml` with an expiry date and come back when it passes, so
  none is forgotten.

## Amendment (#77, 2026-12-14): floors one point under the lowest recent figure

Coverage is not the same from run to run. Scheduled jobs, retries and timeouts take different
paths depending on timing, so the same commit measured on this laptop and in CI differed by up to
0.8 points (onboarding-service lines: 92.51% once, 91.71% in three CI runs). A floor at the figure
rounded down would have failed `main` on its next CI run. Each floor is therefore the lowest of
four clean runs (three on CI, one local), rounded down, less one point. A drop of one to two points
can pass; a deleted test class or an untested feature fails. Each module's POM records the figure
its floors came from.

## Amendment (#79, 2026-12-14): WireMock as a plain container

WireMock runs as a `GenericContainer` (`wiremock/wiremock:3.13.2-3`), and each test stubs it by
posting JSON to its admin API (`/__admin/mappings`, `/__admin/requests/count`). The Testcontainers
module was not needed: with no stub files to load, it would add only a dependency to keep current.
Stubs written as JSON need neither the module nor WireMock's Java client, so WireMock's Jetty stays
out of the build entirely, as decided above.

## Amendment (#80, 2026-12-14): Pact JVM instead of Spring Cloud Contract

Point 3 rested on Spring Cloud Contract being in the Spring Cloud release train. It no longer is:
Spring handed the project to Stubborn.sh in July 2026 and dropped it from the trains, and the
2026.0.0 BOM in the parent POM does not manage it. Its last Spring release, 5.0.3, needs a version
override to run on Boot 4.2 and gets no more fixes. The options were that frozen release, its
successor Stubborn Contract (0.2.5, six months old), Pact JVM, or contracts of our own on WireMock.

Pact JVM 4.7.7 is chosen: maintained, widely known, and the alternative this ADR already weighed.
How it runs here:

- **Consumer-written.** transfer-service's `AccountServicePactTest` runs the real `AccountClient`
  against Pact's mock server and writes the pact into account-service's
  `src/test/resources/pacts/`. Only the fields the client reads are in it.
- **Verified in account-service's build** by `TransferServiceContractTest`: a `@WebMvcTest` slice
  with the real controllers, validation, security rules and problem rendering, and the services
  mocked per provider state. A renamed field, another status or another error code fails that
  build and names the interaction.
- **No broker.** The pact is committed. account-service, built first, verifies the committed file;
  transfer-service's tests then rewrite it, and CI fails if it differs (as for `docs/api/`). A
  changed contract therefore arrives in a PR as a diff, and account-service verifies it there.
- Pact's test-only dependencies (Kotlin, Ktor, Netty) pass the dependency-convergence rule under
  Boot's BOM. One `pact.version` in the parent POM keeps both sides on the same release.
