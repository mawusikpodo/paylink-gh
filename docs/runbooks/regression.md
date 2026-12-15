# Regression suite: the main journeys through the gateway

One command checks that the services work together the way a customer, an admin and a partner
use them: through the gateway, with real logins, real rails (the simulators) and real money
movements. It runs before a release is tagged, and on demand. Background: ADR 005 (end to end)
and `docs/design/phase4-pipeline.md`.

| What | Where |
| --- | --- |
| Collection (Postman v2.1; Postman can import it) | `regression/paylink.postman_collection.json` |
| Where its requests and tests are edited | `regression/build-collection.py` (writes the JSON) |
| Starts the stack, runs Newman, stops the stack | `regression/run.sh` |
| Hands Newman the one-time code from onboarding-service's log | `regression/otp-reader.py` |
| CI | `.github/workflows/regression.yml`: Actions → Regression → Run workflow, a PR that changes `regression/`, and every release (`release.yml` calls it; `docs/runbooks/release.md`) |

## The journeys

Each one checks status codes, balances, and the problem `code` on every refusal.

| # | Journey | What it proves |
| --- | --- | --- |
| 1 | Sign-up and one-time code | Sign up with no token; a wrong code is `422 OTP_INVALID`; the right one creates the login; a second use is `409 SIGNUP_ALREADY_COMPLETED`. The customer logs in like the web app does (PKCE, login form, code exchange). No wallet yet. |
| 2 | KYC and approval | Ghana Card and selfie; a customer cannot approve (`403 FORBIDDEN`); an ADMIN logs in, finds the sign-up in the queue, approves. The wallet opens empty; sending from it is `422 INSUFFICIENT_FUNDS`. |
| 3 | Setup (not a journey) | GHS 500.00 into the wallet through account-service's internal ledger API (not reachable through the gateway), and a second wallet to send to. |
| 4 | Wallet transfer | GHS 100.00: `201 COMPLETED`, both balances move. Over the balance: `422 INSUFFICIENT_FUNDS`; from someone else's wallet: `403 FORBIDDEN`. Nothing moves on a refusal. |
| 5 | MoMo transfer | GHS 50.00 to a MoMo number: `202`, then `COMPLETED` when momo-simulator's signed callback arrives. |
| 6 | Bank transfer with name enquiry | The name enquiry gives the holder (`ACTIVE`), a closed account (`CLOSED`), an unknown one (`404 ACCOUNT_NOT_FOUND`). GHS 25.00 to the open account: `COMPLETED` when GhIPSS settles. GHS 10.00 to the closed account: `REVERSED`, and the money comes back. |
| 7 | Idempotent retry | The same request with the same `Idempotency-Key`: the same transfer (`Idempotent-Replayed: true`), one debit. The key with another amount: `422 IDEMPOTENCY_KEY_REUSED`. |
| 8 | Rate limit | A second customer's first ten transfer requests are let through (`X-RateLimit-Remaining` 9 to 0), the eleventh is `429 RATE_LIMITED` with `Retry-After`. Reads are not limited. |
| 9 | Partner name enquiry | demo-partner (Client Credentials) gets the masked holder name (`Esi R.`) and nothing else; it cannot read a balance or send money (`403 FORBIDDEN`). No token: `401 UNAUTHENTICATED`. |

Every run signs up new customers with new phone numbers and Ghana Cards, so it can run against a
local database that already has data, as often as needed.

## Running it

```bash
deploy/scripts/dev-secrets.sh          # once: secrets and the signing key
./mvnw install -DskipTests             # the jars the script starts (again after any change)
regression/run.sh                      # under a minute: 35 s to start, 15 s of journeys
```

Against the local cluster instead of the jars (#125, `docs/runbooks/local-cluster.md`):
`STACK=k3d regression/run.sh`. auth-service restarts once to create the run's ADMIN, and the
one-time codes come from onboarding-service's pod log. The journeys and the report are the same.

It needs Java 21, Docker, curl, python3 and openssl. It starts Postgres, Redis and Kafka with
docker compose if they are not up. Then it starts the gateway, auth-service, account-service,
transfer-service, onboarding-service and both simulators from their jars, and stops them at the end.
Their ports (8080, 8180, 9000, 8081, 8082, 8083, 8085, 8086, 8185, 8186, 8899) must be free: stop
anything running from your IDE first.

For this run only, auth-service creates an ADMIN, `regression-<run>@paylink.test`, with a random
password. The password, and the client secrets the suite needs, go in
`regression/.work/<run>/environment.json`, readable only by you and ignored by git. GhIPSS status
checks run every 2 s instead of 15, so the bank journey doesn't wait.

## Reading the report

The script prints Newman's report and keeps it in `regression/results/<run>/`, with each service's
log (ignored by git):

| File | What |
| --- | --- |
| `newman.txt` | Every request with its status and time, ✓ or a number per assertion, then a table of failures |
| `junit.xml` | The same as JUnit XML, for CI and the release (#87) |
| `<service>.log` | Each service's JSON log for the run |

A failure reads like this:

```
 2.  AssertionError  balance is GHS 315.00
                     expected '305.00' to deeply equal '315.00'
                     inside "7. Idempotent retry / Debited once: GHS 315.00"
```

The journey and step are in the last line. Find that step in `newman.txt` to see the request and
its status, then the request's `correlationId` in the services' logs (`docs/runbooks/logs.md`).
That example is real: it is what the suite reports when transfer-service runs with
`PAYLINK_PROTECTIONS_ENABLED=false`, the duplicate debit Phase 3 removed.

In CI, the report is the `regression-report` artifact of the run.

## When it fails

- **Before Newman starts** ("did not become healthy", "Port … is in use", "No jar for …"): the
  message says what to do; the failing service's log is in `regression/.work/<run>/logs/`.
- **One assertion in one journey:** a real regression until proven otherwise. Reproduce it with
  the step's request against the same stack, and fix the service, not the test.
- **The whole run after a login step fails with 401s:** the login flow changed (auth-service's
  login page, the `paylink-web` client, its redirect URI). Journeys 1 and 2 log in like the web
  app; fix the login steps in `build-collection.py` only if the web app's flow changed on purpose.
- **A rail transfer never reaches COMPLETED** (the test says how many reads it made, at most 60,
  one a second): check the simulator's log and `docs/runbooks/stuck-transfers.md`.

## Changing the suite

Edit `regression/build-collection.py`, then:

```bash
python3 regression/build-collection.py     # rewrites paylink.postman_collection.json
regression/run.sh
```

Commit both files. Each refusal's check uses the `problem(status, code)` helper, so it checks the
status, `application/problem+json` and the `code` together. Keep the first customer's journeys
to at most ten transfer requests: more and the rate limit (journey 8's subject) would refuse one.
