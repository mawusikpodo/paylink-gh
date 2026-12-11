# Retro: Phase 1, core banking services

- **Dates:** 2026-12-11 (planned weeks 2 to 4)
- **Delivered:** account-service (PR #15) and transfer-service (PR #16), both merged with CI green

## Goal and result

| Phase 1 gate | Result | Evidence |
| --- | --- | --- |
| 100 parallel transfers keep the total balance constant, no negative wallets | Met, in account-service alone and end to end through both services | `PostingServiceIT`, `TransferServiceIT` |
| Testcontainers test: two wallets, transfer, both balances checked | Met, against the real account-service jar | `TransferApiIT` |
| Every transfer transition tested | Met: all 36 status pairs | `TransferStatusTest` |
| ADR 002: double-entry ledger | Written | `docs/adr/002-double-entry-ledger.md` |

111 tests in the build (71 unit, 40 integration). Line coverage: account-service 93%, common 89%.

## What went well

- **Design note before code.** Writing down the failure table (success, refusal, timeout) first meant
  the "timeout leaves the transfer PENDING" rule was a decision, not an accident.
- **Database constraints as a backstop.** Wallets cannot go negative and postings cannot be duplicated
  even if the code is wrong; the race tests prove the code never relies on them.
- **Real services in tests.** Running the account-service jar in a container caught nothing broken this
  time, but it tests the actual HTTP contract, and the paused-container test showed a "timed out"
  debit landing later. That is the strongest argument for the Phase 3 reconciler.
- **The CI check for `docs/api`** keeps the committed OpenAPI specs honest at no extra cost.

## What was hard

- **Spring Boot 4 changes.** The new modular starters and Testcontainers 2 package names,
  `CHAR(3)` needing an explicit JDBC type for Hibernate's schema validation, and Boot's own
  problem-details handler outranking the shared one until it was ordered first.
- **Local toolchain.** The system JDK is 17. Builds and jars need the sdkman JDK 21.
- **Stale `paylink-common` in `~/.m2`.** `./mvnw -pl <service>` compiled against an old copy once;
  the fix (`install` first, or `-am`) is now in the README and CLAUDE.md.
- **Cold CI and first runs** pull the Java runtime image; transfer-service tests take ~20 s warm.

## Deliberately left for later

- History uses OFFSET paging and has no `(account_id, created_at)` index: Phase 7 measures and fixes it.
- `PENDING` transfers after a timeout are not settled yet: Phase 3 retry and reconciler.
- No authentication; services listen on localhost only: Phase 2.

## Changes for Phase 2

- Create the GitHub Projects board and write Phase 2 stories with estimates **before** coding, so the
  "sprint items delivered on time" metric has data. Phase 1 has none.
- Link each PR to its story issue (`Closes #`).
- Keep one PR per service or concern, with a design note first.

## Your notes

<!-- Add your own view: what you learned, what you would explain differently in an interview,
     anything that felt slow or unclear. -->
