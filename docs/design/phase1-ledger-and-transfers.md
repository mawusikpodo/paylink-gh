# Design note: ledger and wallet transfers (Phase 1)

- **Status:** Accepted
- **Date:** 2026-12-11
- **Services:** account-service (port 8081, `account_db`), transfer-service (port 8082, `transfer_db`)

## Goal

Hold GHS correctly in a double-entry ledger and move it between wallets. Done when 100 parallel
transfers keep the total balance constant and no wallet goes negative.

## account-service: the ledger

**Tables** (Flyway `V1__ledger.sql`)

| Table | Holds |
| --- | --- |
| `customer` | id, full name, phone number (unique, `+233XXXXXXXXX`) |
| `account` | id, customer, type `WALLET` or `SYSTEM`, currency `GHS`, status, cached `available_balance`, `version` |
| `ledger_entry` | account, transfer id, posting type `TRANSFER` or `REVERSAL`, direction `DEBIT`/`CREDIT`, amount, balance after, created at |

**Rules**

1. Every posting writes exactly two entries of the same amount, one `DEBIT` and one `CREDIT`, in
   one database transaction. So the sum of all balances is always zero.
2. Balance = credits minus debits. `available_balance` is a cache of that sum, updated in the same
   transaction. A nightly reconciliation job compares the two and logs any account that differs.
3. A `WALLET` can never go below zero: the service checks it, and a `CHECK` constraint enforces it.
   `SYSTEM` accounts can go negative. The seeded `FUNDING` account (fixed id
   `00000000-0000-0000-0000-000000000001`) is how test money enters until the MoMo top-up arrives in Phase 3.
4. **No double spending:** a posting locks both accounts with `SELECT … FOR UPDATE`, always in
   ascending id order so two opposite transfers cannot deadlock. Why pessimistic locking rather
   than `@Version`: see [ADR 002](../adr/002-double-entry-ledger.md).
5. **Idempotent postings:** `(transfer_id, posting_type, direction)` is unique. Replaying a posting
   returns the original result. Replaying the same key with a different amount or accounts returns
   `IDEMPOTENCY_KEY_REUSED`. The duplicate check runs after the locks are taken, so two identical
   concurrent requests are serialised and the second sees the first.

**API**

| Method and path | Purpose | Exposed by the gateway (Phase 2) |
| --- | --- | --- |
| `POST /accounts` | Open a customer and their wallet | yes |
| `GET /accounts/{id}` | Account details | yes |
| `GET /accounts/{id}/balance` | Available balance | yes |
| `GET /accounts/{id}/entries?page=&size=` | Ledger history, newest first | yes |
| `POST /internal/postings` | Debit one account, credit another (called by transfer-service) | no |

## transfer-service: moving money

**Table** `transfer`: id, source account, destination, amount, type (`WALLET`, `BANK`, `MOMO`),
status, failure reason, created and updated timestamps.

**State machine**

```
PENDING ──debit ok──▶ DEBITED ──handed to rail──▶ SENT ──rail confirms──▶ COMPLETED
   │                     │                          │
   └──debit refused──▶ FAILED                       └──rail rejects──▶ REVERSED (money returned)
                         └──hand-off fails──────────────────────────▶ REVERSED
```

The allowed transitions live in one enum, `TransferStatus`; anything else throws, and `COMPLETED`,
`FAILED` and `REVERSED` are terminal. Wallet transfers go `PENDING → DEBITED → SENT → COMPLETED` in
one request, because the single posting both debits the source and credits the destination. Bank
and MoMo transfers stop at `SENT` and finish asynchronously in Phase 3. In Phase 1 the API only
accepts wallet transfers.

**Calling account-service.** The transfer is saved as `PENDING` and committed first. Then
transfer-service calls `POST /internal/postings` over REST, outside any database transaction, with
the transfer id as the idempotency key. Timeouts: 2 s to connect, 5 s to read.

| account-service answers | Transfer becomes | Client gets |
| --- | --- | --- |
| 201 or 200 (replay) | `COMPLETED` | `201` with the transfer |
| 4xx with a `code` (e.g. `INSUFFICIENT_FUNDS`) | `FAILED`, `failure_reason` = the code | that code's problem response, plus `transferId` |
| 5xx, timeout, connection refused | stays `PENDING` (outcome unknown) | `503 SERVICE_UNAVAILABLE`, plus `transferId` |

A timeout does not mean the debit failed: account-service may have applied it. So the transfer
stays `PENDING` and is never marked `FAILED` on a guess. Because the posting is idempotent, a retry
with the same transfer id is safe. Phase 3 adds that retry and a job that settles stuck `PENDING`
transfers.

**API**

| Method and path | Purpose |
| --- | --- |
| `POST /transfers` | Send money from one wallet to another |
| `GET /transfers/{id}` | One transfer and its status |
| `GET /transfers?accountId=&page=&size=` | Transfers in or out of an account, newest first |

**Testing.** Integration tests run the real account-service jar in a container, next to a Postgres
container on the same Docker network (Testcontainers). A test creates two wallets, transfers and
checks both balances in account-service itself. A paused account-service container shows the
timeout path. Stubs (WireMock) and consumer contracts arrive with Phase 4.

## Out of scope for Phase 1

- Authentication and the gateway (Phase 2). Until then the services trust their callers, so they
  only listen on localhost.
- Idempotency keys from clients, retries, circuit breakers, outbox (Phase 3).
- **Performance work, on purpose.** History uses `OFFSET` paging and there is no
  `ledger_entry(account_id, created_at)` index. Phase 7 measures p95 on a realistic volume, then adds
  the index and keyset paging, so the before/after numbers are real.
  (Update: #145 added the index in Phase 5, measured at 2 million entries; p95 674 ms to 10.6 ms.
  Keyset paging is still Phase 7's.)
