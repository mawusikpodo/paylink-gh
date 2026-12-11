# Design note: auth server, API gateway and correlation IDs (Phase 2)

- **Status:** Accepted
- **Date:** 2026-12-11
- **Decision record:** [ADR 003](../adr/003-auth-flows.md) (flows, token lifetimes, keys)
- **Stories:** #19 to #30 (core), #31 to #33 (stretch)

## Goal

Every request enters through one gateway, carries a valid JWT and gets a correlation ID that appears
in every log line it touches. Done when one transfer sent through the gateway shows the same
correlation ID in gateway, transfer-service and account-service logs (#30).

## Services and ports

| Service | Port | Database | New in Phase 2 |
| --- | --- | --- | --- |
| api-gateway | 8080 | none (Redis for rate limits) | yes |
| account-service | 8081 | `account_db` | becomes a resource server |
| transfer-service | 8082 | `transfer_db` | resource server and service client |
| onboarding-service | 8083 | `onboarding_db` | yes |
| auth-service | 9000 | `auth_db` | yes |
| paylink-web (dev server) | 5173 | none | Phase 8; registered as a client now |

Only the gateway and auth-service are reachable from outside. The others listen on the internal
network (in Docker and Kubernetes) or on localhost (in development).

## The request path

A customer sending money, from login to ledger:

```
paylink-web                auth-service                  api-gateway               transfer-service              account-service
    │                            │                            │                            │                            │
1   │─ GET /oauth2/authorize ───▶│                            │                            │                            │
    │◀ login form, password ─────│                            │                            │                            │
    │◀ 302 redirect_uri?code= ───│                            │                            │                            │
2   │─ POST /oauth2/token ──────▶│                            │                            │                            │
    │◀ access + refresh token ───│                            │                            │                            │
    │                            │                            │                            │                            │
3   │─ POST /api/v1/transfers ───────────────────────────────▶│                            │                            │
4   │                            │                            │─ POST /transfers ─────────▶│                            │
5   │                            │                            │                            │─ GET /accounts/{src} ─────▶│
    │                            │                            │                            │◀ 200, or 403 / 404 ────────│
6   │                            │◀ client_credentials ────────────────────────────────────│                            │
    │                            │─ service JWT ──────────────────────────────────────────▶│                            │
7   │                            │                            │                            │─ POST /internal/postings ─▶│
    │                            │                            │                            │◀ 201 posting ──────────────│
    │◀ 201 transfer ───────────────────────────────────────────────────────────────────────│                            │
```

Hops 3, 4 and 5 carry the customer's access token; hop 7 carries transfer-service's own token. Every
hop from 3 onwards also carries `X-Correlation-Id`. The table says what each receiver checks.

| Hop | From → to | Token | Who it identifies | What the receiver checks |
| --- | --- | --- | --- | --- |
| 1–2 | browser → auth-service | none (PKCE code exchange) | — | password, PKCE verifier, exact redirect URI |
| 3 | browser → gateway | user access token | the customer (`sub`, `roles`) | signature, `iss`, `exp`; rate limit keyed by `sub` |
| 4 | gateway → transfer-service | the same user token, passed through unchanged | the customer | signature, `iss`, `exp`, role `CUSTOMER` |
| 5 | transfer-service → account-service (read) | the same user token, relayed | the customer | the source wallet belongs to `sub` (or caller is `ADMIN`) |
| 6 | transfer-service → auth-service | client id and secret | transfer-service | client secret, allowed scopes |
| 7 | transfer-service → account-service (posting) | service token (Client Credentials) | transfer-service | scope `internal.postings` |

**Why two tokens on the way to account-service.** The ownership check (hop 5) must be made as the
customer, so account-service applies its own rule: a customer reads only their own accounts. The
posting (hop 7) moves money between any two accounts, including system accounts, which no customer
may do. Only a service holding `internal.postings` can call it, and a customer token gets 403 there.
If hop 5 returns 403 or 404, transfer-service refuses with 403 `FORBIDDEN` before it saves a transfer.

## auth-service

- Spring Authorization Server. `users` table (id UUID, username = phone number for customers,
  BCrypt hash, enabled, created at) and `user_role` (`CUSTOMER`, `ADMIN`). Clients and authorizations are stored
  in `auth_db` through the framework's JDBC schema, migrated by Flyway.
- Registered clients:

  | Client | Type | Grant | Scopes | Tokens |
  | --- | --- | --- | --- | --- |
  | `paylink-web` | public, PKCE required | authorization_code, refresh_token | `openid`, `profile` | access 15 min, refresh rotated, 8 h cap from login (ADR 003 amendment) |
  | `transfer-service` | confidential | client_credentials | `internal.postings` | access 15 min |
  | `onboarding-service` | confidential | client_credentials | `users.write`, `accounts.write` | access 15 min |

- Access tokens add a `roles` claim for users. `sub` is the user's UUID, never the phone number.
- Signing key: RSA 2048 PEM at `PAYLINK_AUTH_SIGNING_KEY` (path). Locally
  `deploy/secrets/auth-signing-key.pem`, created by a script and ignored by git. Rotation: ADR 003.
- Issuer: `PAYLINK_AUTH_ISSUER`, `http://localhost:9000` in development.
- A local `ADMIN` user is created at startup only when `PAYLINK_ADMIN_USERNAME` and
  `PAYLINK_ADMIN_PASSWORD` are set. No password is ever in a migration.
- `POST /internal/users` (scope `users.write`) creates a customer login; onboarding-service calls it.
  Spec in `docs/api/auth-service.yaml`.
- The login page is Spring Security's default form for now; the web app's own look comes in Phase 8.
- CORS: the token, revocation, JWKS, userinfo and discovery endpoints allow the web app origin only.
- A Client Credentials token has only the scopes requested, so each service asks for its scope.

## Resource servers (account-service, transfer-service, onboarding-service)

One auto-configuration in `libs/common` sets the shared rules, so each service only declares its
endpoint rules:

- JWT checked against the JWKS at `PAYLINK_AUTH_JWKS_URI`, with `iss` checked against
  `PAYLINK_AUTH_ISSUER`. The two are separate because inside Docker the JWKS address
  (`http://auth-service:9000/oauth2/jwks`) differs from the issuer the browser sees.
- `roles` claim → `ROLE_CUSTOMER` / `ROLE_ADMIN`; `scope` claim → `SCOPE_…` authorities.
- `/internal/**` needs a service scope; customer tokens get 403.
- No token or a bad one: 401 `UNAUTHENTICATED`. Valid token, wrong owner or scope: 403 `FORBIDDEN`.
  Both are `ProblemDetail` responses from the shared error handler, so they look like every other
  error.
- Stateless: no sessions, no CSRF (no cookies are used for API calls).
- `/actuator/health` and the OpenAPI docs stay open.

account-service gains `customer.auth_user_id` (Flyway migration, unique) and checks ownership with
`@PreAuthorize`. `POST /accounts` needs `accounts.write` or `ADMIN`: wallets are opened by
onboarding after KYC approval, not by customers directly.

Decided while building #22 and #23:

- A customer gets 403 for an account that does not exist, the same as for someone else's, so
  account ids cannot be probed. Phase 1 customers have no `auth_user_id`; only an `ADMIN` reads them.
- transfer-service: `POST /transfers` is for `CUSTOMER` only (an `ADMIN` does not send money as
  someone). A transfer can be read by its sender, by its recipient (wallet transfers) and by an
  `ADMIN`; anyone else gets 404 `TRANSFER_NOT_FOUND`, not 403, for the same reason. Listing by
  account needs that account to be the caller's (403 otherwise) or `ADMIN`.
- The service token is cached in memory and fetched again a minute before it expires; a 401 from
  account-service drops it. If auth-service refuses the credentials, no posting is sent, so the
  transfer is failed with `SERVICE_UNAVAILABLE`: unlike a timeout, nothing can have moved.
- The shared pieces live in `libs/common` (`gh.paylink.common.security`): the authorities converter,
  the 401/403 problem responses, method security, and `PayLinkResourceServer` to apply them. Each
  service writes only its own endpoint rules. auth-service's `/internal/**` uses them too.

## api-gateway

- Spring Cloud Gateway. Preferred flavour: Server WebMVC, so the servlet-based correlation filter
  and MDC work as in the services. If its Redis rate limiter does not fit, #25 switches to the
  reactive flavour and records why.
- Routes: `/api/v1/accounts/**` → account-service, `/api/v1/transfers/**` → transfer-service,
  `/api/v1/onboarding/**` → onboarding-service. The gateway strips `/api/v1`; services keep their
  unversioned paths. A future `v2` route can point at new paths or a new service.
  Rules for versions, notice periods and the `Deprecation` / `Sunset` headers:
  [api/deprecation-policy.md](../api/deprecation-policy.md) (#29). A route is deprecated with the
  gateway filter `Deprecated=<deprecated on>, <sunset on>`.
- `/internal/**` and `/actuator/**` (other than the gateway's own health) are never routed: 404.
- Validates the JWT (resource server) and passes the `Authorization` header on unchanged.
- Rate limit: 10 transfer requests per minute per `sub`, in Redis; the 11th gets 429 `RATE_LIMITED`
  with `Retry-After` (#26).
- CORS: only the web app origin (`PAYLINK_WEB_ORIGIN`, `http://localhost:5173` locally).

Decided while building #25:

- Server WebMVC stays. It ships `Bucket4jFilterFunctions`, which can keep buckets in Redis, so #26
  needs no reactive gateway.
- Only `/api/v1/**` needs a token. Every other path is let through to routing, where nothing
  matches, so `/internal/**` is 404 rather than 401. Spring Security's firewall rejects `..` and
  encoded slashes (400) before routing, so a path cannot climb out of `/api/v1/accounts/`.
- Routes are config (`application.yml`), with `StripPrefix=2`. `Location` headers get `/api/v1`
  put back, so a client can follow them. The service's `X-Correlation-Id` is dropped from the
  response, because the gateway already set the same one.
- A service that is down or too slow (2 s connect, 10 s read) is 503 `SERVICE_UNAVAILABLE`, not 500.
  The read timeout is longer than transfer-service's 5 s, so transfer-service's own 503 reaches the
  client.
- #27 opened `POST /api/v1/onboarding/signups` and `POST /api/v1/onboarding/signups/*/verify` to callers
  without a token; every other API path still needs one. Details: [onboarding.md](onboarding.md).
- #31 (stretch) added partner clients: role `PARTNER`, the name enquiry only, a quota per partner and
  Micrometer usage metrics. The gateway's actuator moved to its own management port. Details:
  [partner-access.md](partner-access.md).
- #32 (stretch) published the developer portal from `docs/api` (`docs/portal`, GitHub Pages).
- #33 (stretch) put the partner name enquiry behind Kong 3.9 (open source, DB-less) locally, to
  compare a product gateway with this one: [kong.md](kong.md).

Decided while building #26:

- A servlet filter after Spring Security, not the gateway's `Bucket4jFilterFunctions`. The built-in
  filter answers 429 with no body and no `Retry-After`; ours returns the `RATE_LIMITED` problem.
- Only `POST /api/v1/transfers` counts; reading a transfer or polling its status does not.
- Bucket4j token bucket per `sub` in Redis (`paylink:rate:transfers:<sub>`): 10, refilled one every
  6 seconds, so after the 11th request `Retry-After` is at most 6. A fixed one-minute window would
  allow 20 in a few seconds across its edge. Keys expire once the bucket would be full again.
- Responses carry `X-RateLimit-Remaining` (exposed to the web app through CORS).
- Redis down: fail open. The request goes through unlimited and a warning is logged. Redis gets
  500 ms (connect and command), and commands fail at once while it is disconnected, so an outage
  costs transfers little time. Failing closed would stop every customer's transfers because of a
  cache outage; the services still check every request. One line to flip if that call changes.

## Correlation ID

- Header `X-Correlation-Id`. The first service to see a request without one creates a UUID; in
  practice that is the gateway.
- A client-supplied value is kept only if it is at most 64 characters of `[A-Za-z0-9-]`; anything
  else is replaced, so a caller cannot inject text into logs.
- A servlet filter in `libs/common` puts it in MDC as `correlationId`, returns it on the response,
  and clears MDC when the request ends.
- A `RestClient` interceptor puts it on outgoing calls. During a request it replaces any value
  already there: the gateway's proxy copies the client's raw header, and only the checked ID may
  travel. The token request at hop 6 goes through it too, because transfer-service builds its token
  client from Boot's `RestClient.Builder` (Spring Security's default client would skip it).
- Logs are JSON in Logstash format, written by Spring Boot's built-in structured logging (no extra
  library), with `correlationId` on every line of a request. Kafka headers follow in Phase 3.
  Reading them: [runbooks/logs.md](../runbooks/logs.md).

## Onboarding (summary; details with #27 and #28)

Sign-up (phone number) → OTP (6 digits, hashed, 5 minutes, locked after 5 wrong tries) → auth-service
creates the login (`users.write`) → KYC (Ghana Card number, date of birth, selfie) → an `ADMIN`
approves → onboarding-service opens the wallet in account-service (`accounts.write`). Before approval
the customer can log in but has no wallet, so cannot send money.

## Testing

- auth-service: an integration test runs the full PKCE flow (authorize, log in, exchange the code)
  and decodes `sub` and `roles`; a Client Credentials test gets a service token.
- Resource servers: every endpoint's 401 and 403 with real tokens signed by a test key
  (`TestTokens`, in the `paylink-common` test-jar). transfer-service's integration tests run
  auth-service from its jar in a container, signing with that same key, so minted customer tokens
  and real service tokens are checked side by side.
- Gateway: `/internal/**` returns 404; rate limit and reset against Testcontainers Redis.
- Gate (#30): one transfer through the gateway, then the same correlation ID is found in the logs
  of gateway, transfer-service and account-service. Runs in `./mvnw verify` and CI. Done by
  `Phase2GateIT`. The services run from their jars in containers with their real logging setup, and
  every log line is parsed as JSON. The gateway's line is its one-per-request log (`RequestLogFilter`),
  added for this.
  It is checked both with a caller's ID and with one the gateway creates.

## Out of scope for Phase 2

- Revoking access tokens before expiry, refresh-token reuse detection, BFF (ADR 003).
- Multi-factor login and account lockout after failed passwords.
- mTLS between services (with Kubernetes, Phase 5).
- Kafka header propagation for the correlation ID (Phase 3).
- The web app itself (Phase 8); its client is registered now so the PKCE flow can be tested.
