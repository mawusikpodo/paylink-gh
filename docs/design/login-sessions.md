# Login sessions in Redis (#147)

- **Story:** #147, found in #127 (PR #146)
- **Related:** [ADR 003](../adr/003-auth-flows.md) (logins and tokens), [phase5-delivery.md](phase5-delivery.md)

## Problem

auth-service keeps each browser's HTTP session in the pod's memory. A login is three requests on that
session: `/oauth2/authorize` saves the authorization request, `GET /login` issues the form's CSRF
token, and `POST /login` checks it, then goes back to the saved request. When auth-service rolls,
Traefik sends some requests to the old pod for about 1.5 s after the new one is ready. A login that
straddles the two pods finds no session and ends at `/login?error`. It also rules out a second
replica. Since #129, every merge that changes auth-service rolls it.

## Decision

**Sessions in Redis, through Spring Session** (`spring-boot-starter-session-data-redis`).

- The plain repository (`RedisSessionRepository`): one hash per session, with an expiry. No
  secondary indexes, keyspace notifications or `CONFIG` command, so Redis can limit auth-service to
  its own keys.
- Keys under `paylink:auth:session:`. A session expires after 15 minutes without a request. A login
  needs a few minutes at most; after that, the session only lets a browser that already logged in
  skip the form until it expires.
- Attributes are serialised with Java serialization, Spring Session's default. Spring Security
  changes its classes' serial version with each minor release, so after an upgrade old sessions no
  longer read. A session that can't be read counts as absent: the person logs in again, rather than
  getting a 500.

**Redis gets users** (ACLs, Redis 7.4). Today anything that reaches port 6379 can read and write
every key.

| User | Keys | Commands |
| --- | --- | --- |
| `default` (no password) | none | `PING`, for the probes |
| `gateway` | `paylink:rate:*`, `paylink:quota:*` | read, write, Lua scripts (Bucket4j); nothing dangerous |
| `auth-service` | `paylink:auth:session:*` | read, write; nothing dangerous |

- The passwords are a new Secret, `paylink-redis`: one key per user, plus `users.acl`, the ACL file
  Redis loads. That file holds SHA-256 hashes, not the passwords. Generated and sealed like every
  other secret (#128).
- The NetworkPolicy lets auth-service reach Redis, as well as the gateway.
- Locally (compose and the jars), Redis keeps no users. Both apps send credentials only when they are
  set, so nothing changes there.

**Redis down: logins fail cleanly, with no fallback.**

- A login (`/login`, `/oauth2/authorize`) answers 503 while Redis is unreachable. The page says to
  try again in a minute.
- Falling back to memory would bring the rollout bug back without anyone noticing. Sessions would
  also be split between pods.
- Everything that doesn't need a session keeps working: tokens for services (Client Credentials),
  refreshing a token, the JWKS and checking tokens. Someone already logged in stays logged in until
  the refresh token's 8 hours run out.
- Redis isn't in auth-service's health at all (`management.health.redis.enabled: false`): an outage
  must not take the token endpoint down with it. The 503s and a warning in the log show it instead.

## Testing

- Integration test: two auth-service instances share one Redis (Testcontainers). A login started on
  one finishes on the other. Also: an unreadable session means a new login, not a 500. And with
  Redis stopped, a login gets 503 while Client Credentials still works.
- The gateway's rate-limit tests run against a Redis with the `gateway` user.
- On k3d: `login-check.sh` in a loop while auth-service rolls, 0 failures. The regression suite
  without its wait for the old auth-service pod.

## Out of scope

- A second auth-service replica. This makes one possible; whether to run one is #130's call on the
  12 GB node.
- Redis high availability. One Redis is ADR 006's choice. Losing it costs logins in progress, not
  data: sessions are short-lived.

## Decided while building

- **Passwords are written without a newline.** `openssl rand -hex 32 > file` ends with one, and a
  Secret made from that file passes it to the app, while the ACL file had the hash without it. On
  k3d Redis refused auth-service and every login got 503. `render-acl.sh` now refuses a password
  file that ends with a newline.
- **Redis is not in auth-service's health.** Four other services' integration tests start
  auth-service from its jar and wait for `/actuator/health` to say UP; Redis isn't part of those
  tests, and an outage shouldn't mark auth-service down anyway. Without the health check, auth-service
  needs no `INFO`, so its Redis user doesn't get it.
- **The ACL file has no comments:** Redis refuses to start with them. The template keeps them for
  people; the renderers (`render-acl.sh`, `RedisWithUsers`) keep only the `user` lines.
- **`k3d-up.sh` forces ownership** (`helm upgrade --force-conflicts`). After `argocd.sh uninstall`,
  Argo CD's controller still owned the Deployments' fields under server-side apply, and Helm 4
  refused to change them. Found while testing this story on k3d.

## Results (k3d)

| | Sessions in the pod | Sessions in Redis |
| --- | --- | --- |
| Logins while auth-service rolled 3 times | 40 of 380 failed | 0 of 311 failed |
| Login p50 | 0.31 s | 0.37 s |
