# Design note: rail simulators, idempotency and resilience (Phase 3)

- **Status:** Accepted
- **Date:** 2026-12-11
- **Decision record:** [ADR 004](../adr/004-rails-and-idempotency.md) (async rails, keys, outbox)
- **Stories:** #49 to #59

## Goal

Customers send money to MoMo numbers and bank accounts through two simulated rails that fail on
purpose, and no transfer is ever debited twice. Done when a k6 run with simulator faults on shows
the failure rate with and without the protections, and zero duplicate debits with them (#59).

## Components

| Component | New or changed | Role |
|---|---|---|
| `simulators/momo-simulator` | New (#50) | Disbursements and collections; settles later and calls a webhook; fault injection. API on 8085; `/admin/faults` and health on the management port 8185, localhost only |
| `simulators/ghipss-simulator` | New (#51) | Bank name enquiry and transfers; answers status queries; fault injection. API on 8086, management port 8186; four made-up banks seeded |
| `simulators/simulator-support` | New (#51) | What the simulators share: `Faults`, `FaultInjector` and the `/admin/faults` endpoint, as an auto-configuration |
| transfer-service | Changed (#52 to #58) | Idempotency keys, rail clients with Resilience4j, callbacks, jobs, outbox |
| account-service | Changed (#53, #54) | `MOMO_CLEARING` and `GHIPSS_CLEARING` system accounts (Flyway) |
| auth-service | Changed (#50, #51) | Scopes `momo` and `ghipss` for the `transfer-service` client |
| `services/notification-service` | New (#57) | Consumes `transfer-events`, sends simulated SMS |
| Kafka | First used (#56) | Topic `transfer-events`, 3 partitions, keyed by transfer id |

The simulators are their own small Spring Boot apps with their own databases, like real rails: they
know nothing of PayLink's ledger. They trust tokens from PayLink's auth-service, a simplification; a
real rail issues its own credentials.

## A MoMo transfer

```mermaid
sequenceDiagram
    autonumber
    participant App as Web or Android app
    participant TS as transfer-service
    participant AS as account-service
    participant MoMo as momo-simulator
    App->>TS: POST /transfers (MOMO, Idempotency-Key)
    TS->>TS: insert key + transfer PENDING (one transaction)
    TS->>AS: posting: wallet → MOMO_CLEARING (ref = transfer id)
    AS-->>TS: posted
    TS->>TS: DEBITED (+ outbox row)
    TS->>MoMo: POST /disbursements (reference = transfer id)
    MoMo-->>TS: 202 accepted
    TS->>TS: SENT (+ outbox row)
    TS-->>App: 202, Location: /transfers/{id}
    Note over MoMo: settles after a delay
    MoMo->>TS: POST /internal/rails/momo/callbacks (HMAC signed)
    alt paid out
        TS->>TS: COMPLETED (+ outbox row)
    else failed
        TS->>AS: posting REVERSAL: MOMO_CLEARING → wallet
        TS->>TS: REVERSED (+ outbox row)
    end
    TS-->>MoMo: 200
```

The request returns after step 8 at the latest. If the send in step 6 times out or the breaker is
open, the transfer stays `DEBITED` and the client still gets `202`; the dispatch job sends it later.

## A bank transfer

The same until `SENT`, with `GHIPSS_CLEARING` and `POST /transfers` at ghipss-simulator. Before it,
the app calls a name enquiry so the customer sees whose account it is. GhIPSS sends no callback:

```mermaid
sequenceDiagram
    participant Job as status job (transfer-service)
    participant GH as ghipss-simulator
    participant AS as account-service
    loop every 15 s, transfers in SENT
        Job->>GH: GET /transfers/{reference}
        alt SETTLED
            Job->>Job: COMPLETED
        else REJECTED
            Job->>AS: posting REVERSAL
            Job->>Job: REVERSED
        else still processing
            Job->>Job: leave SENT
        end
    end
```

As built (#54): `GET /banks/{bankCode}/accounts/{accountNumber}` (gateway route `/api/v1/banks/**`)
answers the name enquiry from ghipss-simulator: `404 ACCOUNT_NOT_FOUND`, or `503 RAIL_UNAVAILABLE`
when GhIPSS does not answer. A bank transfer's destination is stored as `bankCode:accountNumber`.
An unknown or closed account is refused by the rail at once, so the transfer is reversed in the
same request. The status job (`BankStatusJob`, every 15 s) reads SENT bank transfers without row
locks: two instances checking the same transfer is safe, because a finished transfer never changes
and the ledger posts a reversal once per transfer. A SENT transfer the rail does not know is logged
for reconciliation (#58), never guessed.

## States, and who moves them

```mermaid
flowchart LR
    start(("request")) -->|"transfer and key saved"| PENDING
    PENDING -->|"posting accepted"| DEBITED
    PENDING -->|"posting refused"| FAILED
    DEBITED -->|"rail accepted the reference"| SENT
    DEBITED -->|"rail refused it outright"| REVERSED
    SENT -->|"rail says paid"| COMPLETED
    SENT -->|"rail says failed"| REVERSED
```

| Stuck in | For more than | The reconciliation job (#58) | Why that is safe |
|---|---|---|---|
| `PENDING` | 1 minute | Posts the debit again | The ledger posts a transfer id once; a lost first posting is found, not repeated |
| `DEBITED` | 1 minute | Sends to the rail again | The rail pays a reference once |
| `SENT` | 5 minutes | Asks the rail for the status | Only reads; a result goes through the state machine |
| `SENT`, unknown to the rail after a resend | 30 minutes | Flags it for an admin | No automatic reversal of money that may have been paid |

Each job takes its transfers with `SELECT … FOR UPDATE SKIP LOCKED`, so two instances never work on
the same transfer.

Decided while building (#58):

- **A `SENT` transfer the rail does not know is flagged at once, not sent again.** The rail accepted
  it and gave it its own id; sending again would make a second rail transaction with a new id,
  which the callback check then refuses as a conflict, and it might pay twice if the rail's data
  comes back. A rail losing an accepted payout is an incident for a person. A rail that reports a
  different id is flagged too.
- **A `SENT` transfer still processing after 30 minutes is flagged**, so it cannot wait unnoticed.
- **`DEBITED` stays with `RailDispatchJob`** (#55), which already sends those after 10 s.
- **One run at a time, by advisory lock, instead of `SKIP LOCKED`** (the story asks for a lock).
  Each transfer is settled in its own transaction around calls to account-service and the rails,
  and holding row locks across those calls would block the request and callback paths. The lock is
  a session lock on a connection the run keeps, so it is released if the instance dies.
- **A flag is two columns, not a status** (`flagged_at`, `flag_reason`, V5): the state machine
  stays as it is, no event is sent, and an admin's decision later moves the transfer on normally.
  There is no admin endpoint yet; the runbook says how to settle one until Phase 8.
- **The simulator gained a fault: `lostCallbackRate`** (momo-simulator). It settles a payout and
  never sends its callback, which is how the job is tested, and what #59 needs to measure.
- In tests, the scheduled run is off (`src/test/resources/application.properties`): every cached
  test context shares one database, and one context's run would settle another test's transfers.

## Idempotency keys (#52)

```sql
CREATE TABLE idempotency_key (
    caller        VARCHAR(64) NOT NULL,   -- the token's sub
    key           UUID        NOT NULL,
    request_hash  CHAR(64)    NOT NULL,   -- SHA-256 of the validated request, canonical JSON
    transfer_id   UUID        NOT NULL REFERENCES transfer (id),
    created_at    TIMESTAMPTZ NOT NULL,
    expires_at    TIMESTAMPTZ NOT NULL,   -- created_at + 24 h; a job deletes expired keys
    PRIMARY KEY (caller, key)
);
```

1. Bean Validation runs first. An invalid request is `400` and nothing is stored, so the client
   may fix it and reuse the key.
2. The key row and the `PENDING` transfer are inserted in one transaction. A second request with
   the same key waits on the primary key until the first commits (a 2-second `lock_timeout`, then
   `409` with `Retry-After: 1`), then finds the row.
3. Found, same hash: return the transfer as it stands now, with the status code a new request would
   get (`201` wallet, `202` rail, or the refusal of a `FAILED` one) and `Idempotent-Replayed: true`.
   A wallet transfer still `PENDING` (its first request is running, or its outcome is unknown) is
   `409 IDEMPOTENCY_KEY_IN_PROGRESS` with `Retry-After: 1`, its `transferId` and `Location`.
4. Found, other hash: `422 IDEMPOTENCY_KEY_REUSED`.

As built (#52): the key is looked up before anything else, so a retry is answered without asking
account-service. Postgres reports the lock timeout as SQL state `55P03`, which Spring leaves
uncategorised; transfer-service checks the state itself. An expired key that the hourly job has
not deleted yet is deleted when its key is used again. The hash is of
`{"amount","destination","narration","source","type"}` with sorted keys and two-decimal amounts.

The response is not stored: the transfer is. A client that retries after a lost reply sees the
transfer's current state, which is more useful than a copy of the first reply.

## Callbacks (#53)

As built (#53): callbacks answer `401` for a missing, wrong or stale signature, `404` for an unknown
reference, `409 RAIL_RESULT_CONFLICT` when the result, amount or rail reference contradicts the
transfer (logged as an error), and `503` when a failed payout's reversal cannot be posted yet, so
the rail sends the callback again. A callback may arrive before the reply to the send (the timeout
fault): the transfer goes from `DEBITED` through `SENT` to its result. Without the dispatch job
(#55, #58) a transfer left `DEBITED` by an unreachable rail waits there. The transfer stores the
rail's id (`rail_reference`) and, when reversed, its reason (`rail_reason`). `MOMO_CLEARING` and
`GHIPSS_CLEARING` are added together in account-service's V4.

- `POST /internal/rails/momo/callbacks`, reachable only on the internal network, never through the
  gateway. Body: reference, status, rail transaction id, timestamp.
- Header `X-Momo-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256 of "t.body">` with
  `MOMO_WEBHOOK_SECRET`, compared in constant time; refused when `t` is more than 5 minutes off.
- Unknown reference: `404`, logged. A finished transfer: `200` and nothing changes; a conflicting
  result (failed after paid) is logged as an error for an admin.

## Resilience settings (#55)

| Setting | MoMo | GhIPSS | Why |
|---|---|---|---|
| Time limiter | 3 s | 3 s | The simulators' slow mode adds 2 s; past 3 s the rail is treated as down |
| Retry | 3 attempts, 200 ms × 2ⁿ, ±50% jitter | same | Timeouts and 5xx only; 4xx means the request is wrong |
| Circuit breaker | 50% failures over the last 20 calls, open 30 s, 3 trial calls | same | Stops piling requests onto a rail that is down |
| Bulkhead | 20 concurrent calls | 10 | One slow rail cannot take every request thread |

As built (#55): Resilience4j's core modules, configured in code from `paylink.resilience.rails.*`
(`RailGuards`), not its Spring Boot integration. Retry is the outermost layer, so each attempt counts
in the breaker; 401/403 and a missing token are not retried (our credentials, not the rail), and a
4xx refusal is ignored by the breaker (the rail is working). The time limit runs the call on a
virtual thread, carrying the correlation ID. `RailDispatchJob` sends DEBITED rail transfers older
than 10 s every 5 s while their breaker allows calls; this is the dispatch job the MoMo diagram
refers to. Runbook: [rail-outage.md](../runbooks/rail-outage.md).

Breaker state, retries and calls are Micrometer metrics per rail. The flag
`paylink.transfers.protections.enabled=false` turns off retries and idempotency keys for the
before-and-after measurement only.

## Events (#56, #57)

`transfer-events`, JSON, one event per state change:

```json
{
  "eventId": "6f1c…", "eventType": "TransferStatusChanged", "schemaVersion": 1,
  "transferId": "5d2f…", "type": "MOMO", "status": "COMPLETED", "previousStatus": "SENT",
  "sourceAccountId": "3f6c…", "amount": "150.00", "currency": "GHS", "occurredAt": "…"
}
```

- The destination (a phone number or bank account) is not in the event; a consumer that needs it
  asks transfer-service. Fewer copies of personal data.
- The outbox poller runs every 500 ms under an advisory lock, publishes at most 100 rows in id
  order with an idempotent producer, then marks them sent. Sent rows are deleted after 7 days.
- notification-service keeps processed event ids, so a redelivered event sends no second SMS.
  Retry topics back off 1 s, 10 s and 60 s, then the event goes to `transfer-events.DLT`.

Decided while building (#56):

- **The event is raised by the transfer itself.** `Transfer` records a `TransferStatusChanged` in
  every transition (and at creation, with `previousStatus` null). Spring Data publishes these when the
  repository saves the transfer, inside the save's transaction, and `OutboxWriter` turns each into an
  outbox row there. Its `Propagation.MANDATORY` fails a save outside a transaction rather than lose
  the event. The alternative, a call to the outbox at every place a status changes, would let a new
  code path forget it.
- **Creation is an event too**, so a consumer sees a transfer from `PENDING` on, and a wallet
  transfer produces four events in one transaction.
- **One send at a time, waiting for each acknowledgement.** Sending a batch without waiting is
  faster, but a failed send in the middle could let a later event of the same transfer through
  first. The k6 runs in #59 will show whether it keeps up; if not, send per partition in parallel.
- **The topic is created by the publisher**, when it first reaches Kafka, not at startup, so
  transfer-service starts without Kafka and never waits for it at startup.
- **Found by the outage test:** a send that timed out while Kafka was paused was still written
  when Kafka came back, so that event arrived twice. That is the at-least-once case from ADR 004, so
  the test checks what an idempotent consumer sees (repeats dropped by `eventId`): every transfer's
  events, in order.
- The correlation ID is the request's. Changes made by the scheduled jobs have none yet; giving each
  job run its own ID is left to Phase 6 (observability).

## Measuring it (#59)

k6: 50 virtual users, 10 minutes, a mix of wallet, MoMo and bank transfers, each retried by the
script like a phone on a bad network. Faults on both simulators: 15% `5xx`, 5% timeouts, 2 s latency
on 10% of calls, 5% duplicate callbacks. Two runs, protections off then on. Recorded in
`docs/metrics.md`: the share of transfers that end `FAILED` or `REVERSED` because of a fault, and the
count of duplicate debits (ledger postings that are not explained by a single transfer).

### Decided while building (#59)

- **The load is in `load/`** (`run.sh`, `transfers.js`, `measure.sql`, README). k6 runs from its
  Docker image (`grafana/k6:2.4.0`) against transfer-service directly, not the gateway: its rate limit
  of 10 transfers a minute per customer would measure the gateway, not the protections.
- **"Protections off"** is the switch from #55: rail retries and `Idempotency-Key` off. Breakers,
  bulkheads, time limits, the dispatch job and reconciliation stay on in both runs; the comparison is
  about what a retried request does.
- **Duplicate debits are counted per intent**, not from the ledger alone: every transfer the script
  means to make carries `load <intent>` as its narration, so two transfers for one intent are visible.
- **Same seed, same fault order**: the simulators take `PAYLINK_SIMULATOR_FAULTS_SEED`. Timing still
  decides which request meets which draw, so the runs are alike, not identical.
- **The GhIPSS status job did not keep up.** It checked the 50 oldest SENT bank transfers every 15 s
  (200 a minute) against about 600 bank transfers a minute, so thousands waited. It also did not skip
  flagged transfers (#58): 50 flagged or still-processing transfers at the head of the queue would have
  stopped it for good. Each round now pages through every SENT bank transfer, oldest first, 100 at a
  time and at most 2,000, skipping flagged ones (`BankStatusJobIT`).

### Decided while building (#73)

- **The dispatch job had the same backlog.** It sent DEBITED transfers one at a time, the 50 oldest a
  round, about 100 a minute against a slow, faulty rail, so the #59 runs left about 2,450 waiting 15
  minutes after the load. Each round now pages through every due DEBITED transfer of a rail, oldest
  first, by `(updated_at, id)`, 100 at a time and at most 2,000 (`dispatch-batch-size`,
  `dispatch-max-per-round`), like the status job.
- **In parallel, at most half the rail's bulkhead.** Sends run on virtual threads, gated by a
  semaphore of half the rail's `max-concurrent-calls` (MoMo 10, GhIPSS 5). The bulkhead is shared with
  customers' own sends; a job that filled it would make their calls wait 500 ms and then park their
  transfers too. The bulkhead stays the hard limit either way.
- **It stops when the breaker opens.** Before each send the job checks the rail's breaker; once it is
  open, the rest of the round is left DEBITED for a later round instead of being refused one by one.
- **No transaction is held across a rail call**, so parallel sends take a pool connection only for
  their short status updates (`RailDispatchJobIT`).
- **The run keeps the machine awake** (`systemd-inhibit`) and discards itself if the clock jumps: the
  first attempt slept 8 hours mid-settlement and measured half-settled transfers.

## Out of scope

- End-of-day settlement of the clearing accounts with the rails.
- MoMo top-ups (collections into a wallet): the simulator supports them in #50; the PayLink side
  follows once transfers out work.
- Idempotency keys on wallet creation and sign-up.
