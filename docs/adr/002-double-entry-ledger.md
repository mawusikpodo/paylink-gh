# ADR 002: Double-entry ledger with pessimistic locking

- **Status:** Accepted
- **Date:** 2026-12-11

## Context

account-service holds customer money. A balance must never be wrong, never go negative for a
wallet, and must survive many transfers touching the same wallet at once. Every movement must be
explainable afterwards.

## Decision

1. **Double-entry ledger.** Money moves only through postings. A posting writes one `DEBIT` and
   one `CREDIT` entry of the same amount, so the sum of all balances is always zero. Entries are
   never updated or deleted; a mistake is corrected with a `REVERSAL` posting.
2. **The ledger is the source of truth.** A balance is credits minus debits. `account.available_balance`
   caches it, updated in the same transaction, and a nightly job reconciles the cache with the ledger.
3. **Pessimistic row locks** (`SELECT … FOR UPDATE`) on both accounts of a posting, taken in
   ascending account-id order.
4. **Database constraints back up the code:** a `CHECK` that wallets stay at or above zero, a
   `CHECK` that amounts are positive, and a unique key on `(transfer_id, posting_type, direction)`
   for idempotency.
5. **Money is `BigDecimal` / `NUMERIC(19,2)`**, in GHS only.

## Consequences

- The invariant "total balance is constant" can be tested directly, and is: 100 concurrent transfers
  in the integration tests.
- Transfers on the same wallet run one at a time. This limits throughput on one very busy wallet
  (a merchant), but never produces a wrong balance.
- Ordered locking prevents deadlocks between A→B and B→A transfers.
- The ledger grows forever. Phase 7 adds indexes, keyset paging and possibly monthly partitions.

## Alternatives considered

- **Single balance column, updated in place:** simple, but no audit trail, and a lost update means
  lost money.
- **Optimistic locking (`@Version`):** no waiting, but under contention most attempts fail and must be
  retried. For a hot wallet that means retry storms and unpredictable latency. It fits rarely
  contended rows, not balances.
- **`SERIALIZABLE` isolation:** correct, but serialisation failures need the same retry logic and are
  harder to reason about than explicit locks.
- **Event-sourced balances:** powerful, but heavy for this scope. The append-only ledger already gives
  most of the audit benefit.
