# Progress

Update this at the end of every working session so the next one starts where this one stopped.

**Plan:** https://claude.ai/artifact/8GsYq6zP2cdADEC3gcc132

## Current phase

Phase 5 (weeks 12 to 13): Docker and Kubernetes; gate: merge to `main` deploys automatically, one rollback practised. Stories #120 to #135
(62 points) are on the board in Backlog, created 2026-12-15 from the plan and the Phase 4 retro's
actions; #120 (ADR 006 and design note) goes first. Phases 1 to 4 are complete; #73, the last Phase 3 story, merged in PR #116.

Phase 4 is closed: #76 to #88 merged (PRs #89, #92 to #95, #98, #99, #104 to #107, #112 to #114),
retro in `docs/retros/phase4.md` (only your own notes are missing). First release
[v0.4.0](https://github.com/mawusikpodo/paylink-gh/releases/tag/v0.4.0) published 2026-12-15 with
its evidence, UAT signed off. Required checks on `main`: Lint, Unit tests, Integration tests,
Coverage gate, Dependency scan, Secret scan, CodeQL, since #123 Image scan, Image smoke (amd64)
and Image smoke (arm64), and since #125 Helm charts.

Phase 3 is closed: #49 to #59 merged (PRs #60 to #66, #68, #70, #71, #74), retro in
`docs/retros/phase3.md` (only your own notes are missing).

Phase 2 is closed, stretch stories included: #19 to #33 merged (PRs #34 to #48), retro final in
`docs/retros/phase2.md` (only your own notes are missing); the developer
portal is live at https://mawusikpodo.github.io/paylink-gh/.

## Done

- 2026-12-11: Maven multi-module skeleton (Spring Boot 4.2.0, Spring Cloud 2026.0.0, Java 21),
  `libs/common` with the shared `ErrorCode` enum and tests, Maven wrapper (3.9.16)
- 2026-12-11: `deploy/docker-compose.yml` with Postgres 16 (one database per service), Redis 7.4,
  Kafka 4.3 (KRaft) and Kafka UI
- 2026-12-11: GitHub Actions CI (`./mvnw verify`), PR template, story and bug issue templates
- 2026-12-11: ADR 001, CLAUDE.md, docs folders
- 2026-12-11: Public repo https://github.com/mawusikpodo/paylink-gh; `main` protected (PR,
  passing "Build and test" on an up-to-date branch, linear history, resolved conversations)
- 2026-12-11: CI actions moved to checkout v7, setup-java v6, upload-artifact v7 (first PR)
- 2026-12-11: Phase 1 design note (`docs/design/phase1-ledger-and-transfers.md`) and ADR 002
  (double-entry ledger, pessimistic locking in id order)
- 2026-12-11: Shared RFC 7807 error handler in `libs/common` (auto-configured, `code` on every
  problem, field list on validation errors) plus `PayLinkException`
- 2026-12-11: account-service: customers, GHS wallets, double-entry ledger, idempotent internal
  postings API, nightly reconciliation job, springdoc spec in `docs/api/account-service.yaml`.
  46 tests (25 unit, 21 Testcontainers), including the Phase 1 gate: 100 parallel transfers keep the
  total constant, no negative wallets. Line coverage: account-service 93%, common 89%
- 2026-12-11: Failsafe runs `*IT` classes; CI fails if `docs/api` differs from the generated spec
- 2026-12-11: PR #15 (account-service) merged, CI green
- 2026-12-11: transfer-service: `transfer` table, `TransferStatus` state machine (every one of the
  36 status pairs tested), REST client to account-service (2 s connect / 5 s read), `POST /transfers`,
  `GET /transfers/{id}`, `GET /transfers?accountId=`. Refusals store `FAILED` with the reason;
  timeouts leave the transfer `PENDING` (503 `SERVICE_UNAVAILABLE`) because the debit may still land.
  Integration tests run the real account-service jar in a container: the two-wallet transfer, refusals,
  100 parallel transfers end to end, and a paused account-service that shows a "timed out" debit
  landing later. 56 new tests; the whole build is 102. Spec in `docs/api/transfer-service.yaml`
- 2026-12-11: PR #16 (transfer-service) merged, CI green. Phase 1 tasks and gate ticked in the plan;
  retro in `docs/retros/phase1.md`
- 2026-12-11: PR #18 merged; stories #2 to #13 closed and moved to Done by the board's workflow.
  Phase 2 stories #19 to #33 created on the board (Phase 2, estimates, Backlog)
- 2026-12-11: Phase 1 stories checked against their acceptance criteria. Gaps closed: controller
  slice test (`AccountControllerTest`) and JPA repository test on Postgres (`RepositoryIT`) for #4,
  parallel-transfer result in `docs/metrics.md` for #11. `@WebMvcTest` slices now load the shared
  error handler. Build: 118 tests (79 unit, 39 integration). Corrected earlier notes that said 111
  tests and that Phase 1 had no board
- 2026-12-11: #19: ADR 003 (Authorization Code + PKCE for `paylink-web`, Client Credentials between
  services, RS256 JWTs for 15 minutes, refresh tokens rotated with an 8-hour cap, JWKS key rotation)
  and `docs/design/phase2-auth-and-gateway.md` (request path, which token each hop carries, ports,
  clients and scopes, gateway routes, correlation-ID rules). PR #34 merged
- 2026-12-11: #24: `libs/common` correlation ID: a servlet filter (first in the chain) reads or
  creates `X-Correlation-Id` (kept only if 1 to 64 letters, digits or dashes), puts it in MDC and on
  the response; a `RestClientCustomizer` passes it on outgoing calls. transfer-service now builds its
  client from Boot's `RestClient.Builder`. Both services log JSON (Boot's built-in Logstash format, not
  logstash-logback-encoder). `CorrelationIdIT` proves one ID reaches account-service's logs.
  Runbook `docs/runbooks/logs.md`. Build: 143 tests (102 unit, 41 integration). PR #35 merged
- 2026-12-11: #20: `services/auth-service` (port 9000, `auth_db`): Spring Authorization Server
  (Spring Security 7.2) with clients, authorizations and consents in Postgres (Flyway V1, the
  framework's schema with `text`/`timestamptz`). Service clients `transfer-service` and
  `onboarding-service` come from config and are upserted at startup with BCrypt secrets (at least 32
  characters, from the environment; startup fails without them). Client Credentials only, HTTP Basic,
  RS256 JWTs for 15 minutes. Signing key from a PKCS#8 PEM (`PAYLINK_AUTH_SIGNING_KEY`); `kid` = RFC
  7638 thumbprint. `deploy/scripts/dev-secrets.sh` creates the key and secrets in ignored files. Token,
  JWKS and discovery checked with curl. Build: 166 tests (117 unit, 49 integration). PR #36 merged
- 2026-12-11: #21: `users` and `user_role` tables (Flyway V2, BCrypt `{bcrypt}` hashes, roles
  `CUSTOMER`/`ADMIN`); login form; `paylink-web` public client (PKCE required, exact redirect URIs, no
  consent screen); access tokens 15 minutes with `sub` = user UUID and `roles`; refresh tokens rotate
  with an 8-hour cap from login; logout revokes. Spring Authorization Server gives public clients no
  refresh tokens, so auth-service adds a generator and a public-client authenticator for refresh and
  revoke only (your call; ADR 003 amended). `POST /internal/users` (scope `users.write`) with spec
  `docs/api/auth-service.yaml`; first admin from `PAYLINK_ADMIN_USERNAME`/`PASSWORD`; CORS for the web
  origin. `PkceFlowIT` runs the whole browser flow. Build: 207 tests (139 unit, 68 integration).
  PR #37 merged
- 2026-12-11: #22 and #23 in one PR, because once account-service needs tokens transfer-service
  breaks until it has one. `libs/common` security: `roles` → `ROLE_*`, `scope` → `SCOPE_*`; 401
  `UNAUTHENTICATED` and 403 `FORBIDDEN` as problem responses (with the `Bearer` challenge);
  `@PreAuthorize` refusals as 403, not 500; `PayLinkResourceServer` applies it all, and auth-service's
  `/internal/**` now uses it. `TestTokens` in a `paylink-common` test-jar signs real tokens for tests.
  account-service: `customer.auth_user_id` (Flyway V3, unique; `authUserId` required on
  `POST /accounts`); owner or `ADMIN` reads, `accounts.write` or `ADMIN` opens, `internal.postings`
  posts; a customer gets 403 for unknown accounts too. transfer-service: customers send, the source
  wallet checked by relaying their token to account-service before anything is stored; sender,
  recipient or `ADMIN` read a transfer, anyone else 404; postings carry its own Client Credentials
  token (cached, refetched before expiry); refused credentials fail the transfer since nothing was sent.
  ITs run real auth-service and account-service jars; the auth container signs with the test key.
  Build: 236 tests (143 unit, 93 integration). Module order: common, auth, account, transfer.
  PR #38 merged
- 2026-12-11: #25: `services/api-gateway` (port 8080), Spring Cloud Gateway Server WebMVC 5.1.
  `/api/v1/{accounts,transfers,onboarding}/**` routed with the prefix stripped and put back on
  `Location`. JWT checked at the gateway too; anything outside `/api/v1` is 404. CORS for the web
  origin only. A service that is down gives 503. Correlation IDs: the request's checked ID now
  replaces any copied header on outgoing calls, so a client's unsafe value never travels on.
  transfer-service's token request now carries the ID too: its token client is built from Boot's
  builder. The design note had claimed it already did. `GatewayIT` runs auth-service,
  account-service and transfer-service jars behind the gateway: a transfer end to end, 401s,
  `/internal/**` and `..` paths refused, CORS, the ID in both services' logs, 503. Build: 247 tests
  (145 unit, 102 integration). PR #39 merged
- 2026-12-11: #26: transfer requests limited to 10 a minute per customer at the gateway: a Bucket4j
  token bucket per `sub` in Redis (refill one every 6 s, keys expire), `POST /api/v1/transfers` only.
  The 11th gets 429 `RATE_LIMITED` with `Retry-After`; responses carry `X-RateLimit-Remaining`.
  Fails open when Redis is down (500 ms budget), a decision recorded in the design note.
  `ProblemWriter` in `libs/common` writes problem responses from filters. `RateLimitIT` (Redis in
  Testcontainers) proves the limit, the refill, per-customer buckets, reads not counted and key
  expiry; `RedisDownIT` proves fail-open. Build: 253 tests (145 unit, 108 integration). PR #40
  merged (its first CI run failed when Maven Central answered 429; the rerun passed)
- 2026-12-11: #29: `docs/api/deprecation-policy.md` (what is breaking, at most two live versions,
  6 months' notice for a version and 3 for an endpoint, `Deprecation` / `Sunset` / `Link` headers,
  410 after sunset) and `docs/api/changelog.md`. Gateway route filter `Deprecated=<date>, <date>`
  writes the three headers; `AddResponseHeader` could not, because it splits the HTTP date at its
  comma. `VersioningIT` checks every configured route is under `/api/v1`, that `/accounts` and
  `/api/v2` are 404, and that a deprecated route's headers reach the client. Build: 260 tests
  (148 unit, 112 integration). PR #41 merged
- 2026-12-11: #30, the Phase 2 gate: `Phase2GateIT` sends one transfer through the gateway and
  finds the same correlation ID in the JSON logs of the gateway, transfer-service and
  account-service. It checks a caller's ID and one the gateway creates. The gateway now logs one
  line per request (`method`, `path`, `status`, `durationMs` as fields), which the gate needed and
  on-call can query (runbook updated). Row added to `docs/metrics.md`. Build: 262 tests (148 unit,
  114 integration)

- 2026-12-11: #27, sign-up and OTP: new `onboarding-service` (port 8083, `onboarding_db`). Sign-up
  sends a 6-digit code (console only for now), stored as an HMAC-SHA256 keyed with
  `ONBOARDING_OTP_KEY` and bound to the sign-up id. Codes are valid 5 minutes, and the 5th wrong
  code locks the sign-up (a row lock keeps parallel guesses to 5). A number gets one code a minute
  and 5 a day. The right code creates the login in auth-service with the service's own
  `users.write` token. The gateway opens only these two paths without a token. Client Credentials
  setup moved to `libs/common` (`ServiceTokens`). Design note: `docs/design/onboarding.md`.
  Build: 289 tests (158 unit, 131 integration)
- 2026-12-11: #28, KYC and admin approval. The customer submits Ghana Card number, date of birth
  (18 or older) and a selfie (JPEG or PNG by its bytes, at most 2 MB, stored behind
  `DocumentStore` on local disk). An `ADMIN` reviews the queue and the selfie, then approves or
  rejects with a reason. Approval opens the wallet in account-service with `accounts.write`. One
  Ghana Card per customer. `OnboardingJourneyIT` runs the whole journey through the gateway and
  shows a transfer is refused (403) before approval and reaches the ledger after. `PersonalDataLogIT`
  scans the logs of a full onboarding for the name, phone, card and birth date. Build: 305 tests
  (166 unit, 139 integration)
- 2026-12-11: #31 (stretch), partner access. auth-service has partner clients
  (`paylink.auth.partners`, Client Credentials, `roles: [PARTNER]`, scopes from an allowlist).
  account-service has a name enquiry, `GET /accounts/{id}/holder`, which returns a masked name. The
  gateway lets partners reach only that endpoint, under a per-partner quota in Redis.
  `paylink.partner.requests` is timed per client, outcome and status. The gateway's actuator moved
  to a management port (8180, localhost). `RedisBuckets` is now shared by the transfer limit and
  the partner quotas. Design note: `docs/design/partner-access.md`. Build: 323 tests (171 unit,
  152 integration)
- 2026-12-11: #32 (stretch), developer portal: `docs/portal` builds a Redoc page for each public
  API (accounts, transfers, onboarding) from `docs/api`. A Redocly plugin points them at the
  gateway (`/api/v1`) and drops `/internal/**`. The guide covers getting a partner or customer
  token, example requests, the error codes (generated from `ErrorCode.java`), limits and versions.
  `.github/workflows/portal.yml` builds it on PRs and publishes it to GitHub Pages from `main`.
- 2026-12-11: #33 (stretch), Kong: the partner name enquiry behind Kong 3.9.5 (open source,
  DB-less) with the `jwt`, `rate-limiting` (Redis), `request-transformer` and `correlation-id`
  plugins, in docker-compose under the `kong` profile. `deploy/scripts/kong-config.sh` renders the
  config with the public key. `KongRouteIT` (7 tests) runs it in containers in front of
  account-service. Comparison with Spring Cloud Gateway: `docs/design/kong.md`. Build: 330 tests
  (171 unit, 159 integration).
- 2026-12-11: PR #48 (#33, Kong) merged: Phase 2 done with all stretch stories. Phase 3 stories
  #49 to #59 created on the board (Phase 3, estimates, Backlog), from the plan's Phase 3 section
- 2026-12-11: #49, ADR 004 (`docs/adr/004-rails-and-idempotency.md`) and the Phase 3 design note
  (`docs/design/phase3-rails.md`): rail transfers answer 202 and settle later through per-rail
  clearing accounts; the transfer id is the reference to the ledger and the rails; unclear outcomes
  roll forward; idempotency keys in Postgres, in the transfer's transaction; MoMo by signed webhook,
  GhIPSS by polling; Resilience4j per rail; transactional outbox to `transfer-events`
- 2026-12-11: #50, `simulators/momo-simulator` (port 8085, own `momo_db`): disbursements and
  collections accepted with 202, settled after 2 s, reported by an HMAC-signed callback
  (`X-Momo-Signature: t=…,v1=…`) that is retried with doubling waits, then given up. A client's
  reference is acted on once (200 with the first transaction; 422 for different details; 20
  parallel requests make one row). Faults (failure, timeout, latency, rejection, duplicate
  callback) change at runtime through `/admin/faults` on the management port (8185, localhost).
  Calls need a token with the scope `momo`, now granted to the transfer-service client. 28 tests
  (10 unit, 18 integration), 98% instruction coverage. Build: 359 tests
  (181 unit, 178 integration)
- 2026-12-11: #51, `simulators/ghipss-simulator` (port 8086, own `ghipss_db`): name enquiry
  (`GET /accounts/{bankCode}/{number}`, ACTIVE or CLOSED) on four made-up banks, and transfers
  accepted with 202 that settle to SETTLED or REJECTED after 3 s, followed by
  `GET /transfers/{reference}` (no callbacks). Unknown accounts are 404 and closed ones 409, both
  before anything is recorded; a reference is acted on once per client. The fault code moved to
  `simulators/simulator-support` (an auto-configuration both simulators use). Scope `ghipss`
  granted to the transfer-service client. Build: 377 tests (184 unit, 193 integration)
- 2026-12-11: #52, `Idempotency-Key` on `POST /transfers`: `idempotency_key` table (V2) keyed by
  caller and key, written in the transaction that creates the PENDING transfer. Same key and request:
  the first transfer as it stands, `Idempotent-Replayed: true`; different request 422; still running
  409 with `Retry-After: 1` (also after a 2 s lock wait). Keys last 24 h; an hourly job deletes them.
  100 parallel requests with one key made one transfer and one debit. The gateway's CORS allows the
  header and exposes the marker; the portal documents it. Build: 391 tests (187 unit, 204 integration)
- 2026-12-12: #53, MoMo transfers: `POST /transfers` with `type` MOMO and `destinationPhone` debits
  the wallet into `MOMO_CLEARING` (account-service V4, with `GHIPSS_CLEARING`), sends the payout to
  momo-simulator with the transfer id as reference and its own `momo` token, and answers 202 SENT.
  The signed callback (`/internal/rails/momo/callbacks`) completes it, or reverses the debit.
  Duplicates change nothing; contradictions are 409 and logged. Tested against the real simulator
  jar, which calls back into the test. Found on the way: the simulators crashed at startup on the
  JRE image (`RandomGenerator.getDefault()` needs `jdk.random`); fixed in simulator-support.
  Build: 405 tests (193 unit, 212 integration)
- 2026-12-12: #54, bank transfers: name enquiry at `GET /banks/{bankCode}/accounts/{accountNumber}`
  (new gateway route `/api/v1/banks/**`), and `POST /transfers` with `type` BANK debits into
  `GHIPSS_CLEARING`, sends to ghipss-simulator (own `ghipss` token) and answers 202. `BankStatusJob`
  polls SENT bank transfers every 15 s: SETTLED completes, REJECTED reverses once. Unknown or closed
  accounts are reversed in the request. Rail exceptions are now shared by both rail clients.
  Build: 414 tests (193 unit, 221 integration)
- 2026-12-12: #55, Resilience4j 2.4.0 (core modules, configured in code) around both rail clients:
  3 s time limit, 3 tries with 200 ms × 2ⁿ ±50% backoff on timeouts and 5xx only, a breaker per
  rail (50% of 20 calls, open 30 s, 3 trial calls), bulkheads of 20 (MoMo) and 10 (GhIPSS).
  `RailDispatchJob` sends DEBITED transfers when the breaker lets calls through.
  `PAYLINK_PROTECTIONS_ENABLED=false` turns retries and idempotency keys off for #59's measurement.
  Metrics: `resilience4j.*` tagged by rail, `paylink.rails.dispatch`. Runbook `rail-outage.md`.
  Build: 426 tests (200 unit, 226 integration)
- 2026-12-13: #56, transactional outbox: `outbox` table (transfer-service V4). `Transfer` records a
  `TransferStatusChanged` at creation and in every transition; Spring Data publishes it inside the
  save's transaction and `OutboxWriter` (`MANDATORY`) stores it, so no status changes without its
  event. `OutboxPublisher` sends unsent rows every 500 ms under a Postgres advisory lock, in id
  order, keyed by transfer id, with `X-Correlation-Id` as a header, waiting for each acknowledgement
  and stopping at the first failure; it creates the topic (3 partitions) when it first reaches
  Kafka, so the service starts without it. Sent rows go after 7 days. Contract:
  `docs/api/transfer-events.md` and `transfer-events.v1.schema.json` (a unit test keeps them in
  step). `OutboxIT` pauses Kafka: transfers still complete, events wait, then arrive in order; it
  found that a send timed out during the outage can still arrive, so events are at least once and
  consumers drop repeats by `eventId`. MoMo and bank ITs check each path's exact events. Runbook
  `kafka-outage.md`. Build: 439 tests (207 unit, 232 integration)
- 2026-12-13: #58, reconciliation: `ReconciliationJob` every 30 s under a Postgres advisory lock
  (session lock on its own connection, so each transfer settles in its own transaction around remote
  calls). PENDING over 1 minute: the debit is posted again with the transfer id (found if it landed,
  made if not, FAILED if refused), then the transfer goes on. SENT over 5 minutes: the rail is asked
  (new `MomoClient.status`); paid completes, failed reverses. Unknown to the rail, another rail id, or
  no result after 30 minutes: flagged for an admin (`flagged_at`, `flag_reason`, V5), status kept,
  never touched again. DEBITED stays with `RailDispatchJob`. momo-simulator gained a
  `lostCallbackRate` fault. Metrics `paylink.reconciliation{stuck_in,outcome}` and
  `paylink.transfers.flagged`; runbook `stuck-transfers.md`. In tests the scheduled run is off (shared
  database across cached contexts). Build: 457 tests (214 unit, 243 integration)
- 2026-12-13: #57, notification-service (port 8084, management 8184, `notification_db`): reads
  `transfer-events` and texts customers through a simulated SMS sender. A completed wallet transfer
  texts both sides, a payout the sender, a reversal says the money is back; nothing else sends.
  Phone numbers from account-service's new `GET /internal/accounts/{id}/contact` (scope
  `accounts.contact`, new auth client `notification-service`); events gain `destinationAccountId`
  (wallet transfers only, still version 1). The event id and the SMS rows are one transaction, so a
  repeat sends nothing; events over 24 h old send nothing. Failures: retry topics `-retry-0..2`
  (1 s, 10 s, 60 s), then `transfer-events-dlt`; unreadable events and accounts with no customer go
  straight there. Replay: `POST /admin/deadletters` on the management port. Numbers are masked in
  logs and in the database. Runbook `notification-dead-letters.md`. Tests include a wallet transfer
  through the real transfer-service jar, and account-service paused for the dead-letter path.
  Build: 486 tests (233 unit, 253 integration)
- 2026-12-14: #59, load runs and the Phase 3 gate: `load/run.sh off|on` (k6 2.4.0 in Docker, 50 users,
  10 minutes, 40% wallet / 35% MoMo / 25% bank, both rails at 15% 5xx, 5% timeouts, 10% 2 s latency,
  5% duplicate callbacks, seed 59 for the script and the simulators' new `PAYLINK_SIMULATOR_FAULTS_SEED`).
  Protections off: 618 duplicate debits (GHS 15,745.36) from 618 client retries; on: 0 from 606. No
  transfer FAILED or REVERSED in either; 12.5% / 10.1% still in flight 15 minutes after the load.
  Numbers in `docs/metrics.md`, raw output in `load/results/`. Found and fixed: the GhIPSS status job
  checked 50 bank transfers every 15 s and did not skip flagged ones; it now pages through all of them
  (`BankStatusJobIT`). The run keeps the machine awake and discards itself after a sleep. Parallel
  dispatch of DEBITED transfers is #73. Build: 489 tests (235 unit, 254 integration)
- 2026-12-14: Phase 4 stories #76 to #88 created on the board (Phase 4, estimates, Backlog), from
  the plan's Phase 4 section and the Phase 3 retro's actions
- 2026-12-14: #76, ADR 005 (`docs/adr/005-test-strategy-and-secure-pipeline.md`) and
  `docs/design/phase4-pipeline.md`: five test layers; WireMock in a container, only for replies the
  simulators can't give; Spring Cloud Contract for transfer-service → account-service; JaCoCo floors
  per module at today's figures (line and branch, only ever raised); CodeQL; trivy on the built Boot
  jars and the portal's npm lock; gitleaks; fail on HIGH/CRITICAL with a fix, accepted findings in
  `.trivyignore` with an expiry; SLAs critical 7 / high 30 / medium 90 days; Dependabot grouped
  weekly; seven required checks under a 15-minute budget (CI takes 7 to 9 minutes today). PR #89
- 2026-12-14: #90 (first `found-after-merge` bug): `SignupTest` flaked when a random UUID contained
  `aaaa`; the test now checks for the whole code hash. PR #91
- 2026-12-14: #77, coverage gate: `jacoco:check` in `verify`, line and branch floors per module in
  each POM (one point under the lowest of four clean runs; ADR 005 amended, since runs differ by up
  to 0.8 points). Before: 91.59% lines, 78.77% branches overall; per module in `docs/metrics.md`.
  `deploy/scripts/coverage.sh` prints figures against floors; measure after `clean verify`. PR #92
- 2026-12-14: #81, security baseline on `main` at cd92043 (`docs/security.md`): Trivy 0.77.0 on the
  Boot jars found 6 findings, 3 high (lz4-java 1.11.2 and snappy-java 1.1.10.7, both from
  kafka-clients 4.4.0, in transfer-service and notification-service; unmanaged by Boot's BOM; no
  Kafka compression configured, so low exposure), 0 critical; the portal's only npm package clean.
  gitleaks 8.30.1 over 47 commits: 6 false positives (portal example idempotency keys, the test OTP
  key), allowed narrowly in `.gitleaks.toml`. GitHub secret scanning: 0. CodeQL's baseline comes with
  #83's first run. Tools downloaded at pinned versions and checked against their SHA-256 (Trivy had a
  supply-chain compromise in March 2026 in v0.69.4 to 0.69.6; 0.77.0 is an immutable release). PR #93
- 2026-12-14: #84, all 6 baseline findings fixed the day they were found: the parent POM pins
  lz4-java 1.11.4 and snappy-java 1.1.10.12 over kafka-clients 4.4.0's versions (newest patch on
  each line). `KafkaCompressionLibrariesTest` round-trips a batch with each codec through
  kafka-clients. Rescan: 0 findings in all 9 jars. Drop the pins when kafka-clients ships fixed
  versions. Build: 491 tests. PR #94
- 2026-12-14: #82, scan gates in CI: jobs "Dependency scan" (Trivy on a clean build's Boot jars
  and the portal's tools; fails on HIGH/CRITICAL with a fix unless `.trivyignore.yaml` accepts it
  and its `expired_at` hasn't passed) and "Secret scan" (gitleaks over every commit), both through
  `deploy/scripts/security-scan.sh deps|secrets`, alongside the build. `.github/dependabot.yml`:
  weekly Maven (Spring grouped, minor and patch grouped, majors ignored), Actions and npm. The
  portal's `@redocly/cli` moved into `docs/portal/package.json` with a lock file (`npm ci`). Shown
  failing on GitHub with throwaway PR #96 (closed). PR #95; both checks then made required on `main`,
  all three pinned to GitHub Actions (app 15368). Admins can still bypass ("enforce for admins" off)
- 2026-12-14: #83, CodeQL: `.github/workflows/codeql.yml` on PRs, `main` and Mondays; Java compiled
  with Maven, JavaScript without a build; `security-extended`. Baseline on `main` as it stood: 3 Java
  alerts. Fixed: log injection in the gateway's request log (anything but printable ASCII now `_`,
  `RequestLogFilterTest`) and `bash` by relative path in `KongRouteIT`. The high one,
  `java/spring-disabled-csrf-protection` in `PayLinkResourceServer`, is a false positive (stateless,
  bearer tokens, no cookies; the login form keeps CSRF on): dismissed on `main` as a false positive,
  and the "CodeQL" check (app 57789, GitHub Advanced Security) is now required. Four required checks
- 2026-12-14: PR #97, Dependabot's first: Maven wrapper 3.10.3, bucket4j 8.23.0, lz4-java 1.15.0. It
  asked for a `dependencies` label that did not exist (now created) and ignored `@dependabot rebase`
  (rebased through the API instead)
- 2026-12-14: #78, coverage: `TransferServiceTest` (24 cases: refusals, reversals that can't post
  yet, reconciliation outcomes, callback conflicts, key races, optimistic-lock retries; neighbours
  mocked, repository a map), `TransferExceptionHandlerTest` (the two 503s and the 409), outbox
  gauges checked in `OutboxIT` while Kafka is down, `FaultsEndpointTest`. Found a bug: an
  interrupted caller got Resilience4j's `AcquirePermissionCancelledException` out of `RailGuard`,
  past the services' rail handling (a 500 instead of "stays DEBITED"); now a non-retryable
  `RailUnavailableException`. transfer-service 88.40 → 93.95 lines, 74.53 → 81.13 branches (floors
  92/80); simulator-support 74.68 → 100 / 63.64 → 93.18 (floors 99/92). The rail clients' HTTP
  error paths are left to #79 (WireMock)
- 2026-12-14: #79, WireMock: `RailEdgeCasesIT` (14 cases) against `wiremock/wiremock:3.13.2-3` as a
  plain container, stubbed over its admin API (ADR 005 amended: no module, no client). Found three
  Phase 3 bugs, each filed with `found-after-merge`: an acceptance without the rail id became SENT
  with reference "null" (#100); a 4xx with an unreadable body was re-sent forever (#101); a MoMo
  status without a status threw in reconciliation (#102). Fixed in `MomoClient`/`GhipssClient`.
  #78's `RailGuard` bug filed after the fact as #103. transfer-service 94.59 / 81.94 (floors kept)
- 2026-12-14: #80, contract tests with Pact JVM 4.7.7, not Spring Cloud Contract: Spring dropped
  it from the release train (handed to Stubborn.sh), so ADR 005 is amended. transfer-service's
  `AccountServicePactTest` (10 interactions: access checks, debit, replayed debit, reversal, four
  refusals with their `code`) writes `services/account-service/src/test/resources/pacts/`;
  account-service's `TransferServiceContractTest` verifies it on a `@WebMvcTest` slice with real
  signed tokens. CI fails if the committed pact differs from what the tests write. Renaming
  `replayed` failed account-service's build naming three interactions. Runbook:
  `docs/runbooks/contract-tests.md`
- 2026-12-14: #85, CI as one job per gate: Lint (Spotless: unused imports, trailing whitespace,
  final newline) → Unit tests → Integration tests (compiles again; `skipUTs` skips surefire) →
  Coverage gate (merges both jobs' JaCoCo data, `jacoco:merge@merge-ci`). 9 min 34 s push to last
  check (was about 7 min for one "Build and test"). Required checks on `main` change from "Build
  and test" to Lint, Unit tests, Integration tests and Coverage gate when PR #106 merges
- 2026-12-14: #86, regression suite: a Newman collection (`regression/`) of 9 folders through the
  gateway: sign-up and code, KYC and approval, wallet, MoMo, bank with name enquiry, idempotent
  retry, rate limit, partner name enquiry. Real logins (PKCE). `regression/run.sh` starts the stack
  from the jars; 82 requests, 73 assertions, under a minute. With protections off it catches the
  double debit. `docs/runbooks/regression.md`; CI on demand, on `v*` tags, on PRs changing the suite
- 2026-12-14: #108 (`found-after-merge`): `-DskipTests` had stopped skipping integration tests since
  Spring Boot 4.2 (failsafe 3.6 no longer reads the property); the parent POM defaults `skipITs` to
  `skipTests`. Found by the regression workflow's first run. Fixed in PR #107
- 2026-12-14: #88, Phase 4 gate demo: three throwaway PRs, each blocked by its named required check
  and closed unmerged: #109 failing test (Unit tests: `AccountHolderResponseTest`), #110 coverage
  drop (Coverage gate: transfer-service branches 78.48% against 80%), #111 critical CVE (Dependency
  scan: commons-text 1.9, CVE-2022-42889). Coverage after the phase 94.48 / 83.54% (was 91.59 /
  78.77); 0 vulnerabilities of any severity on `main`; 563 tests (295 unit, 268 integration). Retro:
  `docs/retros/phase4.md`
- 2026-12-14: #87, release evidence: `release.yml` on a `v*` tag runs Build and test (`clean
  verify`), Scans and Regression (called, no longer on its own tag trigger), then publishes a GitHub
  Release with JUnit, JaCoCo, scan and regression reports, the newest k6 run and `SHA256SUMS`, only
  from `main` and with `docs/releases/<tag>.md`. Manual run = dry run (artifact `release-preview`).
  `deploy/scripts/escaped-defects.sh` counts `found-after-merge` issues per release (v0.4.0: 6, all
  fixed). UAT: `docs/uat/v0.4.0.md` (12 business scenarios, sign-off); `KEEP_RUNNING=1
  regression/run.sh` keeps the stack up to walk them in Postman. Runbook `docs/runbooks/release.md`
- 2026-12-15: v0.4.0, the first release: dry run 49416607156 (one Maven Central 429 in the
  regression job, passed on re-run), UAT pre-filled from it (PR #114) and signed off by Mawusi
  Kpodo as the business user (12 of 12 pass, accepted), tag on 0cc918b, release run 49428600108
  published https://github.com/mawusikpodo/paylink-gh/releases/tag/v0.4.0 with test, coverage,
  scan, regression and k6 evidence and `SHA256SUMS` (all verified). Phase 4 closed
- 2026-12-15: #73, the last Phase 3 story: `RailDispatchJob` pages through every due DEBITED
  transfer (100 a page, 2,000 a round) and sends them in parallel, at most half the rail's bulkhead,
  stopping when the breaker opens (`RailDispatchJobIT`). Load run `p3on12150104`: all 24,526
  transfers COMPLETED 6 min 19 s after the load, against 2,463 still in flight at 15 min before.
  transfer-service coverage 94.75% / 81.82%. Merged as PR #116 with a test fix: `MomoTransferIT`
  now resets the MoMo breaker around each test (the faster job opened it within one round, and it
  stayed open into the next test; CI run 49437842496)
- 2026-12-15: #120, ADR 006 (`docs/adr/006-containers-and-delivery.md`) and design note
  `docs/design/phase5-delivery.md`. One Dockerfile packaging the tested jars on
  `eclipse-temurin:21-jre-noble`, UID 10001 with group-0 files (OpenShift-ready), and multi-arch
  images in GHCR gated by `trivy image`. One Helm chart per app and Argo CD with two sources: charts
  from `main`, image tags committed by CI to a `deploy/k3s` branch. Rollback is a revert there,
  and only apps whose digest changed are redeployed. Three facts changed the plan:
  - Oracle's Always Free Arm allowance is now 2 OCPU and 12 GB, so k3s runs on a single node, with
    a 12 GB budget in the ADR;
  - Bitnami's free images no longer get fixes, so the data stores are plain StatefulSets on the
    compose images;
  - ingress-nginx is retired, so ingress uses k3s's Traefik.

  #127 corrected to route to api-gateway, not Kong.
- 2026-12-15: #124 rewritten for one 2 OCPU / 12 GB node (ADR 006).
- 2026-12-15: #121, container images.
  - `deploy/docker/Dockerfile` packages each tested Boot jar in layers on
    `eclipse-temurin:21-jre-noble`, pinned by digest, as UID 10001 with group-0 files.
  - `deploy/scripts/build-images.sh` builds all eight apps in 21 s, or as amd64 and arm64 OCI
    archives in 112 s. The final stage has no `RUN`, so building arm64 needs no emulation.
  - Every image passed readiness and liveness; auth-service also passed under an arbitrary UID.
  - `STACK=images load/run.sh` runs the baseline load from the images with memory limits. At the
    default 75% heap, transfer-service held 98% of 512 MiB. Native Memory Tracking showed about
    270 MiB outside the heap, so the image now uses a 50% heap and `MALLOC_ARENA_MAX=2`, and
    transfer-service gets 768 MiB (ADR 006 amended).
  - The final run (`p3on12151028`, 2 CPUs each) completed all 24,119 transfers with every
    container under 75% at peak.
  - Buildpacks measured, not adopted: 307 MB, but it refuses 512 MiB and leaves an 86 MiB heap once
    tuned to fit.
  - auth-service now says when its signing key exists but can't be read.
  - Stacked on PR #137.
- 2026-12-15: #123, images in CI (PR #139). New jobs:
  - `Image scan`: `security-scan.sh images`, with the same Trivy, rule and ignore file as the jars;
  - `Image smoke (amd64)` and `Image smoke (arm64)`: `deploy/scripts/smoke-images.sh` on a native
    arm64 runner too;
  - `Publish images`: on `main` after every check, amd64 + arm64 to GHCR as `:<commit>`, with an
    SBOM and provenance.

  `release.yml` re-tags the tested images with the version instead of building. The first scan
  failed every image on a HIGH glibc CVE in the JRE base, so the image now applies Ubuntu's updates
  (+60 MB; arm64 publish needs QEMU). CI is 9.4 min.
- 2026-12-19: #132, the regression suite on the deployed cluster
  (`docs/design/regression-deployed.md`).
  - After each Argo CD sync, a Job (`deploy/helm/paylink-regression`, a `PostSync` hook) waits for
    the deploy's tags, then runs the suite inside the cluster. It reads the one-time codes through
    the Kubernetes API, and posts `regression/<environment>` on the deployed commit.
  - `regression-deployed.yml` waits for that result after each merge. It is off until
    `REGRESSION_ENVIRONMENT` is set and the cluster has a token: you create the token.
  - `STACK=env regression/run.sh` runs against any environment, from a file (the retro action).
  - On k3d: the Job passed in 68 s, the on-demand script and STACK=env passed too (73 assertions
    each).
  - Found while rehearsing: Pod Security forbids a probe's host. Argo CD also kept waiting for a
    deleted hook; deleting the Application reset it.
- 2026-12-19: #130, cluster hardening (`docs/security.md`, "Cluster").
  - Egress denied by default. Each app lists where it connects, and nothing reaches the internet
    or the Kubernetes API.
  - A Postgres login per service, with `CONNECT` on its own database only. A sidecar beside
    Postgres keeps the roles, owners and passwords in step. `audit_log` stays the superuser's,
    which closes #131's gap.
  - Kafka has a read-only root filesystem, like every other container.
  - The k3s API server writes an audit log (30 days, 1 GB at most), and there is a read-only
    `support` kubeconfig with expiring tokens.
  - `deploy/scripts/hardening-check.sh`: 51 checks, all passing on k3d. The regression suite passes
    under the new controls (82 requests, 73 assertions).
  - Rehearsed on k3d through Argo CD from `rehearsal/k3s-130`. It found two bugs before merge: DNS
    cut off by an app's first egress rule, and Kafka's config copy.
- 2026-12-17: #131, an audit log of privileged actions.
  - `audit_log` in onboarding-service (KYC approve and reject), account-service (opening an
    account) and both simulators (the fault switch). Actor, action, target, time, outcome and
    correlation id. A trigger makes it append-only, even for the superuser the services connect as.
  - `AuditTrail` in `libs/common`: a success commits with the action, a failure is written on its
    own. One canonical SQL file; a test fails if a service's copy differs.
  - Gap for #130: a least-privilege database user per service, so even DDL can't touch the log.
- 2026-12-17: #129's merge-to-running, measured on #152 and #153 (`docs/metrics.md`).
  - #152, all eight apps: CI 14.1 min on its clean attempt, then 2 min 24 s from the tag commit to
    every pod ready. About 16.5 min from merge to running.
  - Both merges needed a CI rerun for outside services (Docker Hub, Maven Central). #153's cluster
    half was lost to the laptop sleeping.
  - Third merge, #155 (#131's audit log, all eight apps), recorded end to end with no rerun:
    16 min 34 s of CI, 2 min 1 s in the cluster, 18 min 35 s from merge to running. #129 closed.
- 2026-12-17: #145, the ledger's history index.
  - account-service V5 adds `ledger_entry (account_id, created_at DESC, id DESC)`, built
    `CONCURRENTLY`. At 2 million entries a wallet's history p95 went from 674 ms to 10.6 ms.
  - Flyway's lock is session-level in account-service: with the default, the concurrent build
    waited on Flyway's own transaction and never finished. Runbook `docs/runbooks/migrations.md`.
  - `load/history.sh` measures the history (plans and p95); `login-check.sh` can keep its token
    (`TOKEN_FILE`) and accepts a piped password with no final newline.
- 2026-12-16: #147, the login's sessions in Redis.
  - auth-service keeps its HTTP sessions in Redis (Spring Session), keys `paylink:auth:session:*`,
    15 minutes. A session it can't read means a new login, not a 500. Redis down: logins get 503,
    tokens for services keep working (`docs/design/login-sessions.md`).
  - Redis has users now (`deploy/redis/users.acl.template`). Without a password only PING works. The
    gateway and auth-service each reach only their own keys. New Secret `paylink-redis`, generated
    and sealed like the others; the tests run against the same rules (`RedisWithUsers`).
  - On k3d, logins while auth-service rolled three times: 40 of 380 failed before, 0 of 311 after.
    The regression suite no longer waits for the old pod.
  - `k3d-up.sh` installs with `--force-conflicts`, so it works again after `argocd.sh uninstall`.
  - Found on the way: Argo CD's controller ran out of memory (512 Mi) when all eight apps synced
    every resource at once, and crash-looped. It now syncs two apps at a time; the same catch-up
    then peaked at 140 Mi. A merge that changes every app would have hit this (#129).
- 2026-12-16: #129, merging deploys through Argo CD, built and rehearsed on k3d.
  - CI's new `Deploy (tag commit)` job merges each commit of `main` into `deploy/k3s` and commits
    the new tags. Only apps whose jar changed get one: builds are reproducible now
    (`project.build.outputTimestamp`). A late job can't deploy older code.
  - `deploy/scripts/argocd.sh` installs Argo CD 3.6.6 and a root Application. That renders
    `deploy/argocd/apps`: one Application per app, plus the data stores, the edge and the sealed
    secrets, synced automatically with self-heal.
  - Changed from ADR 006: Argo CD refuses two revisions of one repository, so the branch carries
    `main` as well as the tags. Rollback is the "Roll back" workflow, not `git revert`. Decisions
    10 and 12 amended.
  - On k3d, against the images published for `main`, the suite passed. A deploy that never got
    ready dropped 0 of 15,961 requests. Self-heal took about 1 s; a rollback 85 s.
  - The `deploy/*` ruleset is active: only a deploy key gets past it, held by the workflows as
    `DEPLOY_BRANCH_KEY`. Left: that key, and merge-to-running timed on three real merges.
- 2026-12-16: #149, connection pools sized to fit a full rollout.
  - Measured with `load/connections.sh` (busy connections per database every 200 ms) during the p3
    load on images and on k3d.
  - Pools now: transfer-service and account-service 10, auth-service and the simulators 4,
    onboarding-service and notification-service 3; 2 idle each. Postgres has `max_connections` 120.
  - `helm-check.sh` fails if an app with a database has no pool, or if the pools at their most pods
    plus a rollout pass the limit: k3d 86 and k3s 96 of 120.
  - All eight restarted at once under load: before, 91 refusals and 2 crash-looping services; after,
    none, with a peak of 68 connections.
  - `sealed-secrets.sh` restarts a secret's users together again.
- 2026-12-16: #128, sealed secrets, built and tested on k3d.
  - `deploy/scripts/sealed-secrets.sh` installs the controller and fetches its certificate. It
    generates every Secret the charts use, seals them into `deploy/sealed/<env>/`, applies them,
    rotates one at a time and backs up the controller's key. `kubeseal` 0.41.2 is pinned.
  - Rehearsed on a fresh cluster (`CLUSTER=sealtest SECRETS=sealed k3d-up.sh`). The suite passed on
    generated secrets, then again after rotating five of them. A lost controller key was restored.
  - Runbook `secrets.md`; `deploy.md` section 4, and 2.2 now seals the bucket key.
  - Found and fixed: the gitleaks allowances' `paths` hid every secret under `docs/portal/` and
    `/src/test/`. History rescanned clean.
  - Found: seven pools of 10 hold 76 of Postgres's 100 connections, so several services rolling at
    once runs out.
  - Sealing the k3s files waits for the node (#124).
- 2026-12-16: #127, public HTTPS, built and tested on k3d.
  - Ingresses for api-gateway (`api.<domain>`) and auth-service (`login.<domain>`) only. The login's
    routes are an allowlist of exact paths, so `/internal`, `/actuator` and `/v3/api-docs` are 404.
  - New `paylink-edge` chart: the ACME ClusterIssuers, the HTTPS redirect middleware, and a
    NetworkPolicy for the challenge pods.
  - Locally: cert-manager v1.21.3 and Pebble (Let's Encrypt's test CA), with 15-minute certificates,
    so issuance and renewal are seen working. The issuer is now `https://login.127.0.0.1.sslip.io`.
    The regression suite and `load/rollout.sh` go through HTTPS. `k3d-up.sh edge` recovers after a
    cluster restart.
  - `deploy/scripts/login-check.sh` does the PKCE login from outside, with no browser.
  - `docs/deploy.md` section 3 covers the node: a DuckDNS or deSEC name, then Let's Encrypt staging,
    then production.
  - Found: a login in progress fails if auth-service rolls, because sessions are in memory.
  - Running it on the node waits for #124.
- 2026-12-16: #126, backups.
  - A nightly CronJob in `paylink-data` dumps every database. Each dump comes with a fingerprint
    taken in its own snapshot: rows per table, plus every balance for `account_db`.
  - The dumps are encrypted with rclone crypt, uploaded to S3 (Oracle on k3s, an in-cluster
    `rclone serve s3` on k3d), checked, and pruned after 14 days.
  - `deploy/scripts/restore.sh` drills into `<db>_restore`, or `--replace`s with the app stopped.
    Every restore is checked by sha256, fingerprint and the three ledger rules.
  - Restoring 2 million ledger entries, verified, took 15 s. Tested: a backup under load, a
    tampered backup, retention.
  - Runbook `restore.md`; `deploy.md` section 2 covers the Oracle bucket and keys.
  - Found: `ledger_entry` has no index on `account_id`.
  - Running it on the node waits for #124.
- 2026-12-15: #124 started: the node build, tested, before the Oracle account exists.
  - `deploy/cluster/bootstrap-node.sh` hardens Ubuntu 24.04 and installs k3s v1.37.3+k3s1 with
    `k3s-config.yaml`.
  - `deploy/scripts/k3s-kubeconfig.sh` gives kubectl through an SSH tunnel, so 6443 is never open.
  - `docs/deploy.md` section 1 covers Oracle signup to `kubectl top node`.
  - Tested on a local KVM VM: guard, two runs, tunnel, closed API port, no passwords, pod
    networking, encrypted secrets, reboot (deploy.md 1.6).
  - Left for you: the Oracle account, VCN and VM (deploy.md 1.1 and 1.2), then 1.3 and 1.4.
- 2026-12-15: #125, Helm charts.
  - The charts: `deploy/helm/paylink-app` (one chart per app), `paylink-data` (Postgres, Redis and
    Kafka; backups are #126), values per app, and overlays for k3d and k3s.
  - The local cluster: `deploy/scripts/k3d-up.sh` builds it in 238 s; `docs/runbooks/local-cluster.md`.
  - The regression suite passes against it (`STACK=k3d regression/run.sh`).
  - Rolling deploys under load dropped 0 of 10,570 requests, against 40 of 7,798 without the
    `preStop` pause (`load/rollout.sh`).
  - The namespace enforces the restricted Pod Security Standard, and its NetworkPolicies are tested.
  - CI's new `Helm charts` job lints, renders and validates both environments.
  - kind was replaced by k3d at the user's request, since it is the node's own k3s.
  - Installing on the k3s node waits for #124.
- 2026-12-15: #123 closed out. PR #139 merged.
  - `main` now requires 10 checks: `Image scan`, `Image smoke (amd64)` and `Image smoke (arm64)`
    added.
  - Gate demo #140, a base image without Ubuntu's updates, was blocked by `Image scan` alone and
    closed unmerged.
  - The first publish (`c207d7f`) put all eight images in GHCR for amd64 and arm64, with SBOM and
    provenance. They are public and pull anonymously.

## Next

- [ ] Add your own notes to `docs/retros/phase1.md`
- [ ] Run `deploy/scripts/dev-secrets.sh` once on each machine before starting auth-service
- [ ] Add your own notes to `docs/retros/phase2.md`
- [ ] Local setup for #50 and #51: run `deploy/scripts/dev-secrets.sh` again (adds
      `MOMO_WEBHOOK_SECRET`), and create the new databases in the existing Postgres volume once:
      `docker exec paylink-postgres-1 createdb -U paylink momo_db` (and `ghipss_db`)
- [ ] Turn on "enforce for admins" on `main` (Phase 4 retro)
- [ ] Add your own notes to `docs/retros/phase4.md`
- [ ] Run `deploy/scripts/dev-secrets.sh` again: it adds `NOTIFICATION_SERVICE_CLIENT_SECRET`
      (auth-service and notification-service need it)
- [ ] Flagged transfers have no admin endpoint or screen yet: settle them by the runbook until
      Phase 8's admin portal
- [ ] Gateway health and metrics are on the management port now: `localhost:8180/actuator/health`
- [ ] Run `deploy/scripts/dev-secrets.sh` again: it adds `ONBOARDING_OTP_KEY` and
      `DEMO_PARTNER_CLIENT_SECRET` to `deploy/.env`
- [ ] Before deploying onboarding-service anywhere, set `ONBOARDING_DOCUMENTS_DIR` to durable storage
- [ ] Local runs: account-service and transfer-service now need auth-service on 9000, and
      transfer-service reads `TRANSFER_SERVICE_CLIENT_SECRET` from `deploy/.env`. Customer tokens come
      from the PKCE login, so a curl smoke test needs the web app (Phase 8) or an `ADMIN` login
- [ ] Every PR names its stories with `Closes #…` (retro action)
- [ ] Local cluster (#127): the gateway and the login moved from localhost:8080 and :9000 to
      https://api.127.0.0.1.sslip.io and https://login.127.0.0.1.sslip.io. Run `deploy/scripts/k3d-up.sh`
      (adds ports 443 and 8000 to the existing cluster), then `k3d-up.sh edge` after each
      `k3d cluster start`. Trust `~/.kube/paylink-k3d-ca.pem` in Postman or the browser
- [ ] Create the deploy key and its secret `DEPLOY_BRANCH_KEY` (docs/deploy.md 5.1): until then
      the `Deploy` job fails and nothing reaches `deploy/k3s` (#129)
- [ ] Local cluster (#129): Argo CD runs it from Git now; `deploy/scripts/argocd.sh uninstall` before
      going back to `k3d-up.sh apps`
- [ ] Local cluster (#147): an existing cluster needs the new `paylink-redis` Secret before Redis
      gets its users: `deploy/scripts/k3d-up.sh data` makes it (already done on this laptop). Locally
      with the jars, auth-service now needs Redis from compose on 6379

## Open decisions

- Decided 2026-12-11: transfer-service integration tests run the real account-service jar in a
  container (eclipse-temurin:21-jre) on a Testcontainers network with Postgres. WireMock and contract
  tests come in Phase 4. Cost: about 20 s per run to boot account-service; the first run also pulls
  the JRE image.
- Closed 2026-12-11: Phase 2 core (49 points) all landed in the sprint, onboarding included.
- Decided 2026-12-11 (ADR 003): transfer-service checks wallet ownership by relaying the customer's
  token to `GET /accounts/{id}`, and posts with its own service token. Versioning lives at the
  gateway (`/api/v1` stripped); services keep unversioned paths.
- Decided 2026-12-11 (#21, ADR 003 amendment): `paylink-web` gets rotating refresh tokens through a
  small extension of Spring Authorization Server, not BFF or silent re-login. Revisit in Phase 8.
- Done (#22): auth-service's `/internal/**` 401 and 403 are now problem responses, like every
  service's.
- Decided 2026-12-11 (#22/#23): customers get 403 for accounts that do not exist and 404 for
  transfers that are not theirs, so neither can be probed. Phase 1 customers have no login; only an
  `ADMIN` reads them.
- Open: the JWKS holds one key. The rotation in ADR 003 needs a second, verify-only key in the set;
  add it before the first real rotation (Phase 5 at the latest).
- Decided 2026-12-11 (#25): gateway flavour is Server WebMVC. MDC works as in the services, and
  its Bucket4j filter can keep buckets in Redis for #26.
- Decided 2026-12-11 (#26): the rate limit fails open when Redis is down. Flip it if a bank
  reviewer prefers fail-closed.
- Open: settling `PENDING` transfers after a timeout (retry the idempotent posting, then
  `COMPLETED` or `FAILED`) is Phase 3 work. Until then they stay `PENDING`.

## Notes

- Board: https://github.com/users/mawusikpodo/projects/2 (Status: Backlog, Sprint, In progress,
  Review, Done; fields Phase and Estimate). Phase 1 stories are #2 to #13.

- The system `java` on this machine is 17. Use JDK 21:
  `export JAVA_HOME=~/.sdkman/candidates/java/21.0.13.1+2-tem` (or `sdk use java 21.0.13.1+2-tem`).
- Running one module with `-pl` uses `paylink-common` from `~/.m2`, which may be stale. Add `-am`,
  or run `./mvnw install -DskipTests` once after changing `libs/common`.
- The smoke tests left three wallets (+233241234567, +233201112233, +233209998877) and a few
  transfers in the local databases. Harmless; wipe with
  `docker compose -f deploy/docker-compose.yml down -v` if wanted.
