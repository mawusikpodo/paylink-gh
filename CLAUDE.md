# PayLink GH

Portfolio project for a bank Digital Development Engineer role: a mobile-money and
funds-transfer platform built as Spring Boot microservices, with simulated GhIPSS and MoMo
rails, a React web portal and a Kotlin Android app.

- **Plan (source of truth for scope and phases):** https://claude.ai/artifact/8GsYq6zP2cdADEC3gcc132
- **Where we are:** `docs/progress.md`. Read it at the start of a session; update it at the end.
- **Results to record:** `docs/metrics.md` (before/after numbers become CV bullets).

## Stack

Java 21, Spring Boot 4.2, Spring Cloud 2026.0, Maven (use `./mvnw`), PostgreSQL 16 (one
database per service), Redis 7.4, Kafka 4.3 (KRaft), Flyway, Testcontainers, JUnit 5,
Resilience4j, springdoc-openapi. Later: Kubernetes (k3s), Helm, Argo CD, Prometheus/Grafana,
React + TypeScript, Kotlin + Jetpack Compose.

## Layout

```
pom.xml              parent: versions, BOMs, enforcer, JaCoCo
libs/common/         shared error codes, correlation-ID support, DTOs
services/            one Spring Boot app per service (added from Phase 1)
simulators/          momo-simulator, ghipss-simulator (Phase 3)
deploy/              docker-compose.yml, Postgres init, later Helm charts
docs/                adr/, design/, runbooks/, postmortems/, retros/, api/, progress.md, metrics.md
```

## Commands

```bash
docker compose -f deploy/docker-compose.yml up -d   # Postgres, Redis, Kafka, Kafka UI (localhost:8090)
deploy/scripts/dev-secrets.sh                      # once: auth signing key + client secrets (ignored files)
./mvnw verify                                      # build, unit (*Test) + integration (*IT) tests, coverage
./mvnw -pl services/<name> spring-boot:run         # run one service (after ./mvnw install -DskipTests,
                                                   # or -pl uses a stale paylink-common from ~/.m2)
```

## Conventions

- Money is `BigDecimal` in Java and `NUMERIC(19,2)` in SQL, never `double`. Currency is GHS.
- Every schema change is a Flyway migration; never edit an applied migration.
- Errors are RFC 7807 `ProblemDetail` responses carrying a `code` from `gh.paylink.common.ErrorCode`.
- Validate every request DTO with Bean Validation; services trust nothing from the client.
- A service only touches its own database. Cross-service data goes through REST or Kafka events.
- Every endpoint is documented through springdoc; commit the generated spec to `docs/api/`.
- Tests: unit tests for rules (`*Test`, surefire), Testcontainers for anything touching Postgres,
  Redis or Kafka (`*IT`, failsafe). No mocked database in integration tests.
- Business errors throw `gh.paylink.common.PayLinkException(ErrorCode, detail)`; the shared
  `ApiExceptionHandler` (auto-configured from `libs/common`) renders them. The detail is shown to clients.
- A service that calls another is integration-tested against the real one, running from its jar
  in a container (see `services/transfer-service/src/test/.../Containers.java`); build order in
  the parent POM matters.
- Each service's `*ApiIT` regenerates `docs/api/<service>.yaml`; commit it, CI checks it.
- Logs are structured JSON and carry `correlationId` (from Phase 2).
- Work happens on branches through PRs using `.github/pull_request_template.md`. Non-trivial
  features get a one-page note in `docs/design/` first; architecture decisions get an ADR.
- Never commit secrets. Local values live in ignored `.env` files; `deploy/.env.example` shows the keys.
