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
```

The allowed transitions live in one enum, `TransferStatus`, and anything else throws. Wallet
transfers go `PENDING → DEBITED → SENT → COMPLETED` in one request: the single posting debits
the source and credits the destination. Bank and MoMo transfers stop at `SENT` and finish
asynchronously in Phase 3.

transfer-service calls `POST /internal/postings` over REST, with the transfer id as the
idempotency key. A retry after a timeout cannot debit twice.

## Out of scope for Phase 1

- Authentication and the gateway (Phase 2). Until then the services trust their callers, so they
  only listen on localhost.
- Idempotency keys from clients, retries, circuit breakers, outbox (Phase 3).
- **Performance work, on purpose.** History uses `OFFSET` paging and there is no
  `ledger_entry(account_id, created_at)` index. Phase 7 measures p95 on a realistic volume, then adds
  the index and keyset paging, so the before/after numbers are real.
