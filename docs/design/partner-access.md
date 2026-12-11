# Design note: partner access with quotas (#31)

**Decision:** partners get their own Client Credentials clients in auth-service. Their tokens carry
the role `PARTNER` and only the scope `accounts.lookup`. Through the gateway they may call one
endpoint, a name enquiry, under a per-partner quota per minute. Micrometer counts and times their
requests per client.

## What a partner can do

`GET /api/v1/accounts/{id}/holder` is a name enquiry: who holds this wallet, before money is sent
to it. A payment partner or a merchant needs exactly this. It answers with the account id, the
holder's name partly hidden ("Ama M."), the status and the currency. It never returns the phone
number, the balance or the history. Customers and admins may call it too; the web app will use it
to confirm a recipient.

- Only customer wallets answer. System ledger accounts give 404, as unknown ids do.
- account-service requires `SCOPE_accounts.lookup`, `ROLE_CUSTOMER` or `ROLE_ADMIN`.

## Clients

| | Service client (Phase 2) | Partner client (#31) |
|---|---|---|
| Config | `paylink.auth.clients.<id>` | `paylink.auth.partners.<id>` |
| Grant | Client Credentials | Client Credentials |
| Scopes | as configured | only from the partner allowlist: `accounts.lookup` |
| `roles` claim | none | `[PARTNER]` |
| Through the gateway | never (internal calls) | name enquiry only |

- auth-service refuses to start if a partner asks for a scope outside the allowlist. A partner
  with a blank secret is skipped, so developers who never set one are not blocked.
  `deploy/scripts/dev-secrets.sh` creates `DEMO_PARTNER_CLIENT_SECRET` for the local
  `demo-partner`.
- Partner secrets come from the environment only, like service secrets. Each is stored as a
  BCrypt hash.

## Gateway

- **Allowlist:** a `PARTNER` token may call `GET /api/v1/accounts/*/holder` and nothing else.
  Anything else is 403 at the gateway and never reaches a service. Each service's own rules still
  apply behind it.
- **Quota:**
  - Each partner has a token bucket in Redis, keyed by client id:
    `paylink.gateway.partners.quotas.<client-id>` requests a minute, or `default-per-minute`
    (60).
  - Responses carry `X-RateLimit-Limit` and `X-RateLimit-Remaining`. Past the quota the answer is
    429 `RATE_LIMITED` with `Retry-After`.
  - Like the transfer limit, the quota fails open if Redis is down. The limiter code is shared:
    one Redis bucket store, two users.
- **Metrics:**
  - A Micrometer timer `paylink.partner.requests` with tags `client`, `outcome` (`allowed`,
    `quota_exceeded`, `not_limited` when Redis was unavailable) and `status` (the HTTP status).
  - Prometheus exposes it as `paylink_partner_requests_seconds_count` and `_sum` per client.
  - The `client` tag can only take values of registered partners (from verified tokens), so its
    cardinality stays bounded.
- **Management port:**
  - The gateway is the public edge, so its actuator moves to `MANAGEMENT_PORT` (default 8180),
    bound to `MANAGEMENT_ADDRESS` (default 127.0.0.1).
  - That port exposes `health`, `info` and `prometheus`. The public port serves no actuator
    endpoints at all.
  - Kubernetes probes and Prometheus will use the management port (Phase 5, Phase 7).

## Tests

- auth-service:
  - a partner token has `roles: [PARTNER]` and only `accounts.lookup`;
  - a partner asking for another scope is refused;
  - a disallowed partner scope in config stops startup.
- account-service:
  - the name is masked;
  - system accounts and unknown ids give 404;
  - partner, customer and admin tokens are accepted; a service token without the scope is not.
- Gateway (`PartnerAccessIT`, with a real partner token from auth-service):
  - the name enquiry works;
  - every other path is 403;
  - the quota (3 a minute in the test) gives 429 on the 4th call;
  - the management port shows the counts per client and outcome;
  - the public port serves no `/actuator`.
