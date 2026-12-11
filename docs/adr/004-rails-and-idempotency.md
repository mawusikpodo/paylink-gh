# ADR 004: External rails, idempotency keys and reliable events

- **Status:** Accepted
- **Date:** 2026-12-11
- **Design note:** [phase3-rails.md](../design/phase3-rails.md)

## Context

Until Phase 2 a transfer moved money between two PayLink wallets in one ledger posting, and it was
finished when the request returned. Phase 3 sends money out of PayLink: to mobile-money numbers
through a MoMo rail and to bank accounts through GhIPSS. Both are simulated, and both are slow and
unreliable on purpose:

- A rail answers later than PayLink's caller wants to wait, or not at all. A timeout does not say
  whether the rail acted.
- A rail can report a result twice, late, or never.
- A customer's phone loses the reply and the app sends the same transfer again.

The one rule that must hold through all of it: **a customer is debited at most once per transfer,
and every debit ends either paid out or reversed.** Other services (notifications first) also need
to hear about each state change without calling transfer-service.

## Decision

1. **Rail transfers are asynchronous.** `POST /transfers` for `MOMO` and `BANK` answers `202
   Accepted` once the wallet is debited, with the transfer's `Location`. The transfer then moves
   `PENDING → DEBITED → SENT → COMPLETED`, or to `REVERSED` with the money posted back. Wallet
   transfers stay synchronous (`201`). The state machine from Phase 1 is unchanged.
2. **Money in flight sits in a clearing account per rail.** The debit posts from the wallet to a
   new system account, `MOMO_CLEARING` or `GHIPSS_CLEARING`; a reversal posts it back. Settling
   clearing balances with the rails at the end of a day is out of scope.
3. **The transfer id is the reference everywhere.** It is the ledger's posting key (ADR 002) and
   the reference sent to the rail. Every retry, by the client, by Resilience4j or by a scheduled
   job, reuses it, and the ledger and the simulators refuse to act twice on one reference. So
   retrying is always safe, and the code that retries does not need to know whether the last try
   worked.
4. **Unclear outcomes roll forward, never back.** A transfer whose debit or send had no clear
   answer stays where it is. A scheduled job repeats the step with the same reference: the ledger
   or the rail either does it now or reports that it already did. PayLink never guesses "it
   failed", because a late success would then leave money moved for a failed transfer (the Phase 1
   test with a paused account-service shows that debit landing seconds later).
5. **Clients send `Idempotency-Key` on `POST /transfers`, stored in Postgres.** transfer-service
   keeps `(caller, key) → request hash, transfer id` in an `idempotency_key` table in `transfer_db`,
   written in the same transaction that creates the transfer. The same key with the same body
   returns that transfer as it stands now; with a different body, `422 IDEMPOTENCY_KEY_REUSED`. Keys
   are scoped to the caller (the token's `sub`) and kept 24 hours. The header is optional in `v1`,
   because requiring it would break existing clients (the deprecation policy); PayLink's own web
   and Android apps always send it.
6. **MoMo reports results by webhook; GhIPSS is polled.** The MoMo simulator calls transfer-service
   at an internal callback URL, signed with HMAC-SHA256 over a timestamp and the body; callbacks
   older than 5 minutes or with a bad signature are refused. GhIPSS answers status queries, and a
   job polls transfers in `SENT`. A result is applied through the state machine, so a repeated or
   late callback for a finished transfer changes nothing.
7. **Resilience4j wraps each rail client:** retry (at most 3 attempts, exponential backoff with
   jitter, on timeouts and 5xx only), a circuit breaker, a 3-second time limiter and a bulkhead,
   each per rail. When the breaker is open the transfer stays `DEBITED` and the scheduled job sends
   it once the rail recovers. A feature flag turns retries and idempotency keys off, only to measure
   the difference (#59); it is on by default.
8. **Events leave through a transactional outbox.** Every state change writes an `outbox` row in
   the same transaction. One poller at a time (a Postgres advisory lock) publishes rows in order to
   the Kafka topic `transfer-events`, keyed by transfer id, then marks them sent. Delivery is at
   least once, so every consumer is idempotent by event id. Events carry a schema version and the
   correlation ID as a Kafka header.
9. **Stuck transfers are reconciled.** A job finds transfers in `PENDING` or `DEBITED` for more than
   a minute and in `SENT` for more than 5 minutes, and repeats or queries the step (point 4).
   Transfers the rail does not know after the send was repeated are flagged for an admin, not
   reversed automatically.

## Alternatives considered

- **Idempotency keys in Redis with a 24-hour TTL** (the plan's first idea). Redis cannot join the
  Postgres transaction that creates the transfer, so a crash between the two leaves a key with no
  transfer or a transfer with no key. Redis is also allowed to fail open for rate limits (#26); an
  idempotency store that fails open is no store.
- **Publishing to Kafka after the commit, or in a Kafka transaction.** Neither is atomic with the
  Postgres write: a crash in between loses the event or sends one for a change that rolled back.
- **Change data capture with Debezium** instead of a poller. It reads the write-ahead log and needs
  no outbox polling, but adds Kafka Connect to run and learn. The outbox table keeps the option
  open: Debezium can read it later.
- **Polling MoMo too, no webhooks.** Simpler, but real MoMo APIs call back, and webhooks bring the
  problems worth practising: signatures, replays and duplicates.
- **Reversing on timeout.** Faster for the customer when the rail really failed, but wrong when it
  did not, which is how money is lost. Point 4 waits for an answer instead.
- **Making the transfer call synchronous with a long timeout.** Ties a request thread to the
  slowest rail and still leaves the timeout case unanswered.

## Consequences

- No transfer can be debited twice: the ledger refuses a second posting for one transfer id, the
  rails refuse a second payout for one reference, and a retried request finds its transfer by key.
- Clients see `202` and poll the transfer (or get a notification) for rail transfers. The developer
  portal documents it.
- transfer-service grows scheduled jobs (dispatch, status polling, reconciliation, key and outbox
  clean-up). Each must be safe to run on two instances at once (row locks or an advisory lock).
- `transfer_db` gains the `idempotency_key` and `outbox` tables, and `account_db` the two clearing
  accounts, all through Flyway.
- Kafka becomes a runtime dependency for events but not for transfers: if Kafka is down, transfers
  still work and events wait in the outbox.
- Wallet creation and sign-up, whose lost replies also return 409 today, do not get idempotency
  keys yet; the same table design applies when they do.
