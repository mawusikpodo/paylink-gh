# Retro: Phase 2, auth server and API gateway

- **Dates:** 2026-12-11 (planned weeks 5 to 6)
- **Delivered:** 12 of 12 core stories (#19 to #30, 49 points) through PRs #34 to #44, each with
  CI green and its story closed by `Closes #`. Then 3 of 3 stretch stories (#31 to #33, 10 points)
  through PRs #46 to #48. That makes 59 of 59 points.

## Goal and result

| Phase 2 goal | Result | Evidence |
| --- | --- | --- |
| Gate: one correlation ID visible across gateway, transfer and account logs | Met, for a caller's ID and one the gateway creates | `Phase2GateIT`, `docs/metrics.md` |
| auth-service issues tokens: PKCE with rotating refresh for the web app, Client Credentials for services | Met | ADR 003, auth-service ITs |
| account- and transfer-service are resource servers with 401 and 403 tested | Met; customers see only their own wallets and transfers | `AccountSecurityIT`, `TransferApiIT`, `ServiceTokenIT` |
| One gateway for `/api/v1`, with rate limiting and a versioning policy | Met: 10 transfers a minute per customer, fail-open if Redis is down | `GatewayIT`, `RateLimitIT`, `RedisDownIT`, `VersioningIT` |
| Onboarding end to end | Met: sign-up, code, KYC, admin approval, wallet; no transfer before approval | `OnboardingJourneyIT`, `KycApiIT`, `PersonalDataLogIT` |
| Stretch: partner access with quotas and usage metrics | Met: one masked name enquiry per partner, a per-partner quota in Redis, requests timed per client | `PartnerAccessIT`, `docs/design/partner-access.md` |
| Stretch: developer portal | Met: Redoc pages for the three public APIs and a guide, published from `main` | `docs/portal`, https://mawusikpodo.github.io/paylink-gh/ |
| Stretch: one route behind a product gateway | Met: the name enquiry behind Kong 3.9.5, compared with Spring Cloud Gateway | `KongRouteIT`, `docs/design/kong.md` |

330 tests in the build at the end of the phase (171 unit, 159 integration), up from 118 at the end
of Phase 1. The core stories brought it to 305 and the stretch stories added 25. Line coverage, measured
after the core stories: auth-service 96%, api-gateway 96%, account-service 93%, onboarding-service 92%,
transfer-service 90%, common 81% (common's own unit tests only; the services exercise the rest).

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

- **The stretch stories reused what the core had built.** Partner clients are a new kind of
  client in auth-service, and their quota uses the Redis buckets from the transfer limit. The
  portal is generated from the specs the `*ApiIT` tests already write.
- **Building with Kong gave a better comparison than reading about it.** `KongRouteIT` runs Kong
  against the real service, so each limit in `docs/design/kong.md` has a test behind it.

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
- **Kong's open-source plugins do less than ours.** The `jwt` plugin takes a fixed public key, not
  the JWKS. It does not check the issuer or the scopes. Its rate limit counts in fixed minute
  windows, and its refusals are not problem responses. So account-service's scope check is what
  keeps that route safe.

## Deliberately left for later

- Retrying a login or wallet creation whose reply was lost returns 409: Phase 3 idempotency keys.
- `PENDING` transfers after a timeout are still not settled: Phase 3 reconciler.
- One-time codes go to the console, not SMS: notification-service later.
- Selfies are on local disk under the temp directory: MinIO in Phase 7.
- The JWKS needs a second, verify-only key before signing keys can rotate.
- No per-IP limit on the open sign-up endpoints; only per phone number.
- Kong's key is copied in by `kong-config.sh`, so a signing-key rotation means rerunning the script.

## Changes for Phase 3

- Keep the design-note-first habit and the "decided while building" section; it is the most useful
  part of each note in hindsight.
- When a test needs a clock, give it one it controls from the start, in whole milliseconds.
- Watch the integration test time; if a full build passes 10 minutes, split the gateway journeys
  into their own profile.

## Your notes

### Interview questions on Phase 2

Claude drafted these answers from the code, ADR 003 and the design notes. Check each one, and
rewrite it in your own words once you can say it without looking. Mark the ones to go over again.

**1. Why does the web app use Authorization Code with PKCE, and the services Client Credentials?**
A browser app can't keep a secret: anyone can read its JavaScript. So `paylink-web` is a public
client with no secret. PKCE replaces the secret. On login the app makes a random code verifier and
sends only its SHA-256 hash (the code challenge). When it swaps the authorization code for tokens, it
sends the verifier, and auth-service checks it matches the hash. Someone who steals the code from the
redirect can't use it without the verifier. Services run on our servers, can keep a secret, and act
for themselves rather than a user, so they use Client Credentials: client id and secret for a token.

**2. How does a service check a token without calling auth-service each time?**
Tokens are JWTs signed with auth-service's RSA private key (RS256). Each resource server fetches the
public keys once from the JWKS endpoint, caches them, and checks the signature, expiry and issuer
locally. The token's `kid` header says which key signed it.

**3. Why are access tokens 15 minutes, and what are refresh tokens for?**
A JWT can't be revoked before it expires, because services check it alone. Keeping it short limits
what a stolen token can do. The refresh token gets a new access token without logging in again. It
rotates on every use (the old one stops working) and has a hard cap of 8 hours from login, so a
stolen refresh token has a limited life. Known gap: we don't yet detect a replayed old refresh token
(reuse detection); ADR 003 says to close it before the web app ships.

**4. How do you rotate the signing key without downtime?**
Publish the new public key in the JWKS next to the old one. Wait until every service has refreshed
its cache, then sign with the new key. Remove the old key once the last token it signed has expired.
Open item: the JWKS holds one key today, so this hasn't been done yet.

**5. Why does a customer get 403 for an account that doesn't exist, not 404?**
So nobody can probe for accounts. If "not yours" gave 403 and "doesn't exist" gave 404, an attacker
could find real account ids by trying them. Both give the same answer. Transfers do the same the
other way round: one that isn't yours is 404, like one that doesn't exist.

**6. Why does transfer-service use two different tokens?**
To check the customer owns the source wallet, it forwards the customer's own token to
`GET /accounts/{id}`, so account-service applies the customer's rights, not the service's. To post to
the ledger, it uses its own Client Credentials token with the `internal.postings` scope. A customer
token never has that scope, so a customer can't post ledger entries even by calling
account-service directly.

**7. What is a correlation ID for, and why does the gateway check it?**
One ID follows a request through the gateway, transfer-service and account-service, so on-call can
find every log line for one transfer. A filter, first in the chain, reads `X-Correlation-Id` or makes
one, puts it in the logging context and passes it on outgoing calls. A client's value is kept only if
it is 1 to 64 letters, digits or dashes, so nobody can inject text into our logs.

**8. How does the transfer rate limit work, and what happens when Redis is down?**
A token bucket per customer (the token's `sub`) in Redis: 10 tokens, one back every 6 seconds. The
11th transfer in a minute gets 429 with `Retry-After`. Redis holds the buckets so every gateway
instance shares them. If Redis is down, the limit fails open: transfers go through unlimited and a
warning is logged. The reason is that a cache outage shouldn't stop all payments, and the services
still check every request. A bank's risk team may prefer fail-closed; it's a one-line change.

**9. Why Spring Cloud Gateway and not Kong?**
We built one route behind Kong to compare. Kong's open-source `jwt` plugin takes a fixed public key
instead of the JWKS, so key rotation becomes a manual step. It checks neither the issuer nor scopes.
Its rate limit counts in fixed minute windows, and its errors aren't our problem format. Our gateway
does all of these and is tested with the services. Kong would make sense with many teams and APIs to
manage, or with its paid plugins. See `docs/design/kong.md`.

**10. How are one-time codes stored, and why not in plain text?**
As an HMAC-SHA256 keyed with a server secret (`ONBOARDING_OTP_KEY`) and bound to the sign-up id.
Someone who reads the database can't recover the codes or reuse a stored value on another sign-up.
Codes last 5 minutes, and the fifth wrong code locks the sign-up. A row lock stops parallel guesses
from getting more than 5 tries.

**11. How do you know personal data stays out of the logs?**
`PersonalDataLogIT` runs a whole onboarding, failures included, then searches every log line for the
name, phone number, Ghana Card number and birth date it used. The rule is tested, not just stated.

**12. Why does each service have its own database?**
A service can change its schema without breaking others, and one service can't corrupt another's
data. Other services get its data only through its API or events. The cost: no joins across services
and no transaction across them. That's why Phase 3 needs idempotency keys and the outbox.

**13. What is the outbox pattern, and why does transfer-service use it?** (Phase 3, #56)
A service can't write to its database and to Kafka in one transaction. Update the transfer and then
crash before sending, and nobody hears it completed. Send first and then roll back, and everyone
hears about a transfer that never happened (the dual-write problem). So the event is written to an
`outbox` table in the same transaction as the status change: both commit, or neither. A publisher
job reads unsent rows every 500 ms in id order, sends each to Kafka keyed by transfer id, and marks
it sent once Kafka acknowledges. If Kafka is down, rows wait and transfers keep working. It stops
at the first failure, so one transfer's events stay in order. An advisory lock lets one instance
send at a time. Delivery is at least once: a crash after Kafka stored an event but before it was
marked sent sends it again (the outage test saw this), so consumers drop repeats by `eventId`. To
stop anyone forgetting the outbox, `Transfer` records an event in every transition, and Spring Data
publishes it inside the save's transaction. The alternative is change data capture (Debezium reading
the write-ahead log): lower latency, but another system to run.

**14. What is the advisory lock in the outbox publisher for?** (Phase 3, #56)
With two transfer-service instances, both publishers poll the same outbox. Without coordination they
send every event twice, and worse, one can send a transfer's SENT event while the other is still
stuck on its DEBITED event, so order breaks. An advisory lock is a Postgres lock on a number the
code picks ("outbox" in ASCII), not on a table or row. Each round starts with
`pg_try_advisory_xact_lock(key)`: one instance gets `true` and publishes; the other gets `false` at
once and skips the round. `xact` means it is released at commit or rollback, also when an instance
crashes, so there is no unlock to forget. `try` means nobody holds a connection waiting. We did not
use `SELECT ... FOR UPDATE SKIP LOCKED`, the usual way to share a queue table: it lets instances send
in parallel, which reorders one transfer's events. The cost is one sender at a time; if #59 shows
that is too slow, use one lock per Kafka partition. `OutboxIT.oneInstanceSendsAtATime` holds the lock
from another connection and shows nothing is sent until it is released.

**15. How does PayLink settle a transfer that got stuck?** (Phase 3, #58)
Messages between transfer-service, the ledger and the rails get lost: a debit's reply times out
(the transfer stays PENDING), or MoMo pays but its callback never arrives (it stays SENT). Marking
them failed after a timeout is wrong: the debit may land later, and a refund on top would take money
out of the ledger. So unclear outcomes roll forward, never back (ADR 004). Every 30 s a job, one
instance at a time (a Postgres advisory lock, held on its own connection because each transfer is
settled in its own transaction around remote calls), finds PENDING transfers older than a minute and
posts the debit again with the same transfer id. The ledger posts an id once, so a debit that landed
is found, one that never arrived is made, and a refused one fails the transfer. For SENT transfers
older than 5 minutes it asks the rail: paid completes, failed reverses with the wallet credited back.
If the rail does not know a payout it accepted, reports another payout id, or has no result after 30
minutes, the transfer is flagged for an admin: no money moves, the status stays, and the job leaves
it alone. Resending would create a second rail transaction and could pay twice. It is tested by
making transfers stuck for real: a simulator fault that loses callbacks, a debit posted with no
reply, and a payout deleted from the simulator's database.

### My own reflections

- What was new to me:
- What I'd explain differently:
- What felt slow or unclear:
- One habit to keep, one to drop:
