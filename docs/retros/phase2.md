# Retro: Phase 2, auth server and API gateway

- **Dates:** 2026-12-11 (planned weeks 5 to 6)
- **Delivered:** 12 of 12 core stories (#19 to #30, 49 points) through PRs #34 to #44, each with
  CI green and its story closed by `Closes #`. Stretch stories #31 to #33 (10 points) not started.

## Goal and result

| Phase 2 goal | Result | Evidence |
| --- | --- | --- |
| Gate: one correlation ID visible across gateway, transfer and account logs | Met, for a caller's ID and one the gateway creates | `Phase2GateIT`, `docs/metrics.md` |
| auth-service issues tokens: PKCE with rotating refresh for the web app, Client Credentials for services | Met | ADR 003, auth-service ITs |
| account- and transfer-service are resource servers with 401 and 403 tested | Met; customers see only their own wallets and transfers | `AccountSecurityIT`, `TransferApiIT`, `ServiceTokenIT` |
| One gateway for `/api/v1`, with rate limiting and a versioning policy | Met: 10 transfers a minute per customer, fail-open if Redis is down | `GatewayIT`, `RateLimitIT`, `RedisDownIT`, `VersioningIT` |
| Onboarding end to end | Met: sign-up, code, KYC, admin approval, wallet; no transfer before approval | `OnboardingJourneyIT`, `KycApiIT`, `PersonalDataLogIT` |

305 tests in the build (166 unit, 139 integration), up from 118 at the end of Phase 1. Line coverage:
auth-service 96%, api-gateway 96%, account-service 93%, onboarding-service 92%, transfer-service 90%,
common 81% (from its own unit tests only; the services exercise the rest).

## What went well

- **Real services in every integration test.** Each service is tested against the jars of the
  services it calls, and the gateway tests run all five services together. This caught bugs a
  mock would have hidden:
  - The token request carried no correlation ID, because Spring Security's default client
    ignores Boot's builder.
  - Gateway responses had a duplicate `X-Correlation-Id`.
  - The onboarding route's path did not match what the service served.
- **Design notes paid off again.** Writing the onboarding states and failure cases first made
  rules like "auth-service down leaves the code usable" deliberate, and each one has a test.
- **The retro actions worked.** Every PR named its stories, so the board moved to Done by
  itself, and the stories were on the board with estimates before coding.
- **Personal data rules are tested, not just stated.** A test scans the logs of a whole
  onboarding, failures included, for the values it used.

## What was hard

- **Spring Security 7 and Spring Cloud Gateway (WebMVC) details**:
  - `FACTOR_*` authorities and `resource_metadata` in the `WWW-Authenticate` header;
  - the gateway splitting filter arguments at commas, which broke the `Sunset` date and needed
    a custom filter;
  - `@DynamicPropertySource` outranking inline test properties.
- **Clocks and precision.** Postgres stores microseconds and rounds, so an exact expiry test failed
  until the test clock used whole milliseconds. A shared test clock that earlier tests move on
  also broke a date-of-birth test.
- **Test run time.** The gateway's tests now start Postgres, Redis and five services (about 50 s
  before the first test). It is fine for now but grows with every service.
- **CI flakiness from outside.** One run failed on a Maven Central 429. A rerun fixed it.

## Deliberately left for later

- Retrying a login or wallet creation whose reply was lost returns 409: Phase 3 idempotency keys.
- `PENDING` transfers after a timeout are still not settled: Phase 3 reconciler.
- One-time codes go to the console, not SMS: notification-service later.
- Selfies are on local disk under the temp directory: MinIO in Phase 7.
- The JWKS needs a second, verify-only key before signing keys can rotate.
- No per-IP limit on the open sign-up endpoints; only per phone number.

## Changes for Phase 3

- Keep the design-note-first habit and the "decided while building" section; it is the most useful
  part of each note in hindsight.
- When a test needs a clock, give it one it controls from the start, in whole milliseconds.
- Watch the integration test time; if a full build passes 10 minutes, split the gateway journeys
  into their own profile.

## Your notes

<!-- Add your own view: what you learned, what you would explain differently in an interview,
     anything that felt slow or unclear. -->
