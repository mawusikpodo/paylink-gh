# Progress

Update this at the end of every working session so the next one starts where this one stopped.

**Plan:** https://claude.ai/artifact/8GsYq6zP2cdADEC3gcc132

## Current phase

Phase 0: setup (week 1)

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

## Next

- [ ] Install JDK 21 locally (see README)
- [ ] Create the GitHub Projects board (Backlog, Sprint, In progress, Review, Done)
- [ ] Write the Phase 1 stories on the board with estimates
- [ ] Start Phase 1: account-service and transfer-service

## Open decisions

- None yet.
