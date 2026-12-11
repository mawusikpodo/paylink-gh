# PayLink GH

A mobile-money and funds-transfer platform: Spring Boot microservices behind an API gateway,
with simulated GhIPSS (bank transfer) and mobile-money rails, a React web portal and a native
Android app. Built to show secure, reliable, observable payment engineering end to end.

> **Demo project.** It moves test money between simulated rails only. Never enter real card
> details or real personal data.

**Status:** Phase 1 (core banking services): account-service (double-entry ledger) and
transfer-service (wallet transfers with a state machine). See [docs/progress.md](docs/progress.md).

## What it will do

- Sign up, verify by OTP and complete KYC
- Hold a GHS wallet backed by a double-entry ledger
- Send money to another wallet, a bank account (GhIPSS simulator) or a MoMo number (MoMo simulator)
- Survive flaky rails: idempotency keys, retries with backoff, circuit breakers, an outbox and reconciliation
- Run on Kubernetes with CI/CD, security scanning, dashboards, alerts and runbooks

## Architecture

Services: `auth`, `onboarding`, `account`, `transfer`, `notification`, `api-gateway`, plus
`momo-simulator` and `ghipss-simulator`. Each service owns its PostgreSQL database; services
talk over REST and Kafka. See [ADR 001](docs/adr/001-architecture.md).

## Run locally

Requirements: JDK 21, Docker with Compose. Maven comes with the wrapper (`./mvnw`).

```bash
# 1. Start Postgres, Redis, Kafka and Kafka UI
docker compose -f deploy/docker-compose.yml up -d

# 2. Build and test everything (unit tests, then Testcontainers integration tests)
./mvnw verify

# 3. Run the services (install first so each one sees the current libs/common)
./mvnw install -DskipTests
./mvnw -pl services/account-service spring-boot:run
./mvnw -pl services/transfer-service spring-boot:run
```

| Service | Port | Swagger UI | Spec |
| --- | --- | --- | --- |
| account-service | 8081 | http://localhost:8081/swagger-ui/index.html | [docs/api/account-service.yaml](docs/api/account-service.yaml) |
| transfer-service | 8082 | http://localhost:8082/swagger-ui/index.html | [docs/api/transfer-service.yaml](docs/api/transfer-service.yaml) |

Until the gateway arrives in Phase 2 the services have no authentication, so they listen on
`127.0.0.1` only. To give a wallet test money, post from the seeded `FUNDING` system account
(`00000000-0000-0000-0000-000000000001`) to `POST /internal/postings`.

Kafka UI is at http://localhost:8090. Postgres listens on `localhost:5432` (user `paylink`,
password `paylink-dev`, local only), with one database per service.

### Installing JDK 21

On Debian/Ubuntu, either use [SDKMAN](https://sdkman.io) (`sdk install java 21-tem`) or the
[Adoptium apt repository](https://adoptium.net/installation/linux/) (`temurin-21-jdk`), then
point `JAVA_HOME` at it.

## Documentation

| Folder | Contents |
| --- | --- |
| [docs/adr](docs/adr) | Architecture decision records |
| [docs/design](docs/design) | One-page design notes per feature |
| [docs/api](docs/api) | OpenAPI specs |
| [docs/runbooks](docs/runbooks) | What to do when an alert fires |
| [docs/postmortems](docs/postmortems) | Incident write-ups from game days |
| [docs/metrics.md](docs/metrics.md) | Before/after measurements |

## License

[MIT](LICENSE)
