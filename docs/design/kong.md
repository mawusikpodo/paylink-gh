# Design note: one route behind Kong, compared with Spring Cloud Gateway (#33)

**Decision:** Kong Gateway 3.9.5 (open source, DB-less) serves one route locally: the partner name
enquiry, `GET /api/v1/accounts/{id}/holder`. It runs from `deploy/docker-compose.yml` under the
`kong` profile. Spring Cloud Gateway stays PayLink's gateway; Kong is here to learn a product
gateway hands-on and compare the two.

## Why Kong, not WSO2 API Manager

Both are common in front of bank APIs. Kong runs as one container with a YAML file and no database.
WSO2 API Manager is a full product: publisher, developer portal and key manager, a database, and a
few GB of memory for a single route. For a stretch story Kong gives more hands-on time per hour.
WSO2's model (APIs published to a portal, subscriptions, its own key manager) is noted below.

The open-source `kong` image stops at 3.9.5. Newer releases (3.16 today) ship only as
`kong/kong-gateway`, the Enterprise build, which runs in a free mode without a licence. A bank would
weigh that: features such as the OpenID Connect plugin and sliding-window rate limiting
(`rate-limiting-advanced`) are Enterprise-only.

## The route

`deploy/kong/kong.template.yml`, rendered by `deploy/scripts/kong-config.sh` (it puts in the public
half of auth-service's signing key) into `deploy/kong/kong.yml`, which git ignores.

| Concern | Spring Cloud Gateway (`services/api-gateway`) | Kong (`deploy/kong`) |
|---|---|---|
| Token check | Resource server: keys from auth-service's JWKS, issuer, expiry | `jwt` plugin: RS256 signature with a public key in the config, expiry |
| Who is a partner | The `PARTNER` role in the token | A Kong consumer per partner, matched on the token's `sub` (client id) |
| Scope | Checked by account-service | Not checked by Kong; account-service checks it |
| Path | `/api/v1` stripped for every route | `request-transformer` rewrites one regex route |
| Quota | Bucket4j token bucket in Redis, per client, own code (#31) | `rate-limiting` plugin, Redis, fixed minute windows, per consumer |
| Redis down | Requests go through, counted `not_limited` | Requests go through (`fault_tolerant`) |
| Errors | RFC 9457 problem with a `code` | `{"message": "..."}` from Kong, problem responses from the service |
| Correlation ID | `X-Correlation-Id`, a valid one from the client is kept | `correlation-id` plugin, same header |
| Usage metrics | Micrometer, per client, outcome and status | `prometheus` plugin (not enabled here) |
| Change | Java and YAML, a build, JUnit tests | Declarative YAML, reloaded without a build |

## What building it showed

- **Keys.** The open-source `jwt` plugin takes a fixed public key per consumer; it cannot fetch
  auth-service's JWKS. A key rotation means rendering the config again and reloading Kong, for
  every partner. Spring follows the JWKS by itself. The Enterprise OpenID Connect plugin closes
  this gap.
- **No issuer or scope check.** Kong uses `sub` only to find the consumer. A token is refused when
  no consumer has its `sub`: customers and services get 401 at Kong. Anything else, such as the
  `accounts.lookup` scope, is left to account-service. That check in the service is why the route
  stays safe; `KongRouteIT` shows a partner token without the scope passing Kong and getting 403.
- **Fixed windows.** Kong counts per calendar minute, so a partner can send twice its quota across
  the edge of a minute. The Spring gateway's token bucket refills evenly and does not allow that.
- **Two error shapes.** Kong's own refusals (401, 404 for no route, 429) are `{"message": ...}`, not
  PayLink's problem responses. A client would branch on two formats. Kong's error templates or a
  small plugin could fix it.
- **Defaults to check.** Kong's correlation generator `uuid#counter` adds `#1`, which PayLink's
  services reject as an ID and replace, so logs would not match. The config uses `uuid`.
  `KONG_HEADERS=latency_tokens` hides `Server` and `Via`, which give away Kong's version.
- **What Kong does well.** Adding a route, a key check and a quota took about 60 lines of YAML and
  no code. Changing a quota is an edit and a reload. Logs and latency headers come free, and
  OpenResty is fast.

## When I would pick which

- **A product gateway (Kong, WSO2, Apigee)** when many teams publish many APIs to many consumers:
  onboarding API consumers, keys, subscription plans, analytics and a portal matter more than
  custom logic, and a platform team runs the gateway for everyone. WSO2 adds the publishing
  workflow and its own developer portal and key manager on top of what Kong gives here.
- **Spring Cloud Gateway** when the gateway's rules belong to the domain: PayLink's per-customer
  transfer limit and its error contract are code, tested with the services in one build, by a team
  that writes Java. That is PayLink today.
- **Both** is a common bank layout: a product gateway at the edge for partners (keys, quotas,
  portal), and a service gateway inside for the apps.

## Running it

```bash
deploy/scripts/dev-secrets.sh             # once: the signing key and secrets
deploy/scripts/kong-config.sh             # renders deploy/kong/kong.yml
docker compose -f deploy/docker-compose.yml --profile kong up -d
# auth-service as usual; account-service where Kong's container can reach it (the Docker
# bridge address, not 0.0.0.0, so it stays off your network):
SERVER_ADDRESS=172.17.0.1 java -jar services/account-service/target/account-service-0.1.0-SNAPSHOT.jar
curl -H "Authorization: Bearer $PARTNER_TOKEN" http://localhost:8800/api/v1/accounts/<wallet>/holder
```

Kong listens on `localhost:8800` (proxy) and `localhost:8801/status`; its Admin API is off. The
partner token comes from auth-service as on the
[developer portal](https://mawusikpodo.github.io/paylink-gh/#tokens).
`172.17.0.1` is Docker's usual bridge address on Linux (`ip -4 addr show docker0`).

## Tests

`services/account-service/.../kong/KongRouteIT` runs Kong 3.9.5 and Redis in containers in front of
the account-service under test. It renders the config with the real script and template, then
checks:

- a partner gets the masked name, with Kong's quota headers and no `Server` or `Via`;
- customer and service tokens, no token, a token signed by another key, and an expired token are 401;
- a partner token without the scope passes Kong and is 403 from account-service;
- every other path and method is 404;
- the call after the quota is 429 with `Retry-After`.
