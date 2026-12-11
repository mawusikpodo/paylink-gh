# Retro: Phase 1, core banking services

- **Dates:** 2026-12-11 (planned weeks 2 to 4)
- **Delivered:** 12 of 12 stories (#2 to #13, 39 points) on the PayLink GH board, through
  account-service (PR #15), transfer-service (PR #16) and a gap-closing PR, all with CI green

## Goal and result

| Phase 1 gate | Result | Evidence |
| --- | --- | --- |
| 100 parallel transfers keep the total balance constant, no negative wallets | Met, in account-service alone and end to end through both services | `PostingServiceIT`, `TransferServiceIT` |
| Testcontainers test: two wallets, transfer, both balances checked | Met, against the real account-service jar | `TransferApiIT` |
| Every transfer transition tested | Met: all 36 status pairs | `TransferStatusTest` |
| ADR 002: double-entry ledger | Written | `docs/adr/002-double-entry-ledger.md` |

118 tests in the build (79 unit, 39 integration). Line coverage: account-service 93%, common 89%
(measured before the gap-closing PR).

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

- **Stories drifted from the code.** PRs #15 and #16 left `Closes #` blank, so all 12 stories sat
  open in Backlog after the work merged. Checking them against their acceptance criteria found
  two real gaps: #4 asked for controller slice and repository tests, and #11 asked for the result in
  `docs/metrics.md`. A follow-up PR closed both.

## Deliberately left for later

- History uses OFFSET paging and has no `(account_id, created_at)` index: Phase 7 measures and fixes it.
- `PENDING` transfers after a timeout are not settled yet: Phase 3 retry and reconciler.
- No authentication; services listen on localhost only: Phase 2.

## Changes for Phase 2

- Read the story's acceptance criteria before starting it, not after merging.
- Every PR names its stories with `Closes #…`, so merging moves them to Done.
- Write the Phase 2 stories with estimates on the board before coding.
- Keep one PR per service or concern, with a design note first.

## Your notes

<!-- Add your own view: what you learned, what you would explain differently in an interview,
     anything that felt slow or unclear. -->
