# ADR 001: Microservices, a database per service, and Kafka

- **Status:** Accepted
- **Date:** 2026-12-11

## Context

PayLink GH moves money between wallets, bank accounts (via a simulated GhIPSS switch) and
mobile-money numbers (via a simulated MoMo provider). The project exists to demonstrate the
skills a bank's digital engineering team uses: service boundaries, secure APIs, reliable
integration with unreliable external rails, controlled releases and production operations.

## Decision

1. **Microservices along business boundaries:** auth, onboarding, account (ledger),
   transfer, notification, plus an API gateway and two rail simulators. Each is a Spring Boot
   application in this Maven multi-module repository.
2. **One PostgreSQL database per service.** A service never reads another service's tables;
   it calls that service's API or consumes its events. Locally all databases live in one
   Postgres container (`deploy/postgres/init-databases.sql`).
3. **Kafka for events between services** (for example `transfer-events`), written through a
   transactional outbox so a state change and its event can never disagree.
4. **Synchronous REST for queries and commands that need an immediate answer** (for example
   checking a balance before a debit).

## Consequences

- Each service can be tested, scaled and deployed on its own, and failures are contained.
- Cross-service consistency needs explicit design: idempotency keys, an outbox, retries and a
  reconciliation job (Phase 3) instead of one database transaction.
- More moving parts to run locally; Docker Compose and later Kubernetes absorb that.
- A monolith would be simpler for a team this size. The split is deliberate, because the
  target role works with microservices and asynchronous messaging.

## Alternatives considered

- **Modular monolith:** simpler, but would not exercise service-to-service auth, distributed
  tracing or event-driven integration.
- **Shared database:** easier joins, but couples services and hides ownership of data.
- **RabbitMQ instead of Kafka:** fine for work queues; Kafka was chosen for replayable event
  history and because it is common in banking event pipelines.
