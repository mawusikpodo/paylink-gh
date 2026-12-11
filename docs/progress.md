# Progress

Update this at the end of every working session so the next one starts where this one stopped.

**Plan:** https://claude.ai/artifact/8GsYq6zP2cdADEC3gcc132

## Current phase

Phase 1: core banking services (weeks 2 to 4). account-service done on branch
`feature/phase1-account-service`; transfer-service next.

## Done

- 2026-12-11: Maven multi-module skeleton (Spring Boot 4.2.0, Spring Cloud 2026.0.0, Java 21),
  `libs/common` with the shared `ErrorCode` enum and tests, Maven wrapper (3.9.16)
- 2026-12-11: `deploy/docker-compose.yml` with Postgres 16 (one database per service), Redis 7.4,
  Kafka 4.3 (KRaft) and Kafka UI
- 2026-12-11: GitHub Actions CI (`./mvnw verify`), PR template, story and bug issue templates
- 2026-12-11: ADR 001, CLAUDE.md, docs folders
- 2026-12-11: Public repo https://github.com/mawusikpodo/paylink-gh; `main` protected (PR,
  passing "Build and test" on an up-to-date branch, linear history, resolved conversations)
- 2026-12-11: CI actions moved to checkout v7, setup-java v6, upload-artifact v7 (first PR)
- 2026-12-11: Phase 1 design note (`docs/design/phase1-ledger-and-transfers.md`) and ADR 002
  (double-entry ledger, pessimistic locking in id order)
- 2026-12-11: Shared RFC 7807 error handler in `libs/common` (auto-configured, `code` on every
  problem, field list on validation errors) plus `PayLinkException`
- 2026-12-11: account-service: customers, GHS wallets, double-entry ledger, idempotent internal
  postings API, nightly reconciliation job, springdoc spec in `docs/api/account-service.yaml`.
  46 tests (25 unit, 21 Testcontainers), including the Phase 1 gate: 100 parallel transfers keep the
  total constant, no negative wallets. Line coverage: account-service 93%, common 89%
- 2026-12-11: Failsafe runs `*IT` classes; CI fails if `docs/api` differs from the generated spec

## Next

- [ ] Push `feature/phase1-account-service` and open the PR; merge when CI is green
- [ ] transfer-service: `transfer` table, `TransferStatus` state machine with a test per
      transition, REST client to `POST /internal/postings`, endpoints, Testcontainers test
      (two wallets, transfer, assert both balances) across both services
- [ ] Create the GitHub Projects board (Backlog, Sprint, In progress, Review, Done)
- [ ] Write the Phase 1 stories on the board with estimates

## Open decisions

- How transfer-service's integration test runs account-service: real app in a container,
  or WireMock for the posting API plus a contract test (Spring Cloud Contract is planned for Phase 4).

## Notes

- The system `java` on this machine is 17. Use JDK 21:
  `export JAVA_HOME=~/.sdkman/candidates/java/21.0.13.1+2-tem` (or `sdk use java 21.0.13.1+2-tem`).
- The smoke test left one wallet (+233241234567) in the local `account_db`. Harmless; wipe with
  `docker compose -f deploy/docker-compose.yml down -v` if wanted.
