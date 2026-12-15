# Retro: Phase 3, rail simulators, idempotency and resilience

- **Dates:** 2026-12-11 to 2026-12-14 (planned weeks 7 to 9)
- **Delivered:** 11 of 11 stories (#49 to #59, 46 points) through PRs #60 to #66, #68, #70, #71
  and #74, each with CI green and its story closed by `Closes #`. One follow-up opened: #73.

## Goal and result

| Phase 3 goal | Result | Evidence |
| --- | --- | --- |
| Gate: before and after failure rates recorded; zero duplicate debits | Met: 618 duplicate debits (GHS 15,745.36) with protections off, 0 with them on; no transfer failed in either run | `docs/metrics.md`, `load/results/` |
| Simulated MoMo and GhIPSS rails with faults switchable at runtime | Met: failures, timeouts, latency, rejections, duplicate and lost callbacks; seeded for repeatable runs | momo- and ghipss-simulator ITs, `FaultsAutoConfigurationTest` |
| Idempotency keys on transfers | Met: 100 parallel requests with one key made one transfer and one debit | `IdempotencyIT` (#52) |
| MoMo and bank transfers through clearing accounts, settled later | Met: MoMo by signed callback, GhIPSS by polling; a failed payout is reversed once | `MomoTransferIT`, `BankTransferIT`, ADR 004 |
| Resilience4j per rail: time limit, retry, breaker, bulkhead | Met, with a switch to turn retries and keys off for the measurement | `RailGuardTest`, `RailResilienceIT`, `ProtectionsOffIT`, runbook `rail-outage.md` |
| Transfer events that are never lost: transactional outbox | Met: Kafka paused mid-test, transfers still complete, events arrive in order after | `OutboxIT`, runbook `kafka-outage.md` |
| Stuck transfers settle without a person | Met: PENDING and SENT roll forward; what can't be settled safely is flagged | `ReconciliationIT`, runbook `stuck-transfers.md` |
| notification-service texts customers from events | Met: one SMS per event, retry topics, dead letters with replay | notification-service ITs, runbook `notification-dead-letters.md` |

489 tests in the build at the end of the phase (235 unit, 254 integration), up from 330 at the end
of Phase 2. A full `./mvnw verify` takes 6 min 16 s on this laptop. Line coverage: ghipss-simulator
99%, momo-simulator 98%, api-gateway 96%, auth-service 95%, notification-service 95%,
account-service 94%, onboarding-service 92%, transfer-service 88%, common 81%, simulator-support
75% (its own unit tests only; the simulators exercise the rest).

## What went well

- **The load test found a bug no test had.** The GhIPSS status job checked 50 bank transfers every
  15 s, 200 a minute against about 600 a minute of load, and it did not skip flagged transfers. 50
  flagged ones at the head of the queue would have stopped bank settlement for good. Each round now
  pages through every waiting transfer (`BankStatusJobIT`).
- **Measuring needed a switch, and it was built early.** `PAYLINK_PROTECTIONS_ENABLED` went in with
  Resilience4j (#55), so #59 ran the same code both ways rather than an old build against a new one.
- **Duplicate debits were counted, then checked against the ledger.** Every load transfer names the
  intent it was made for, so duplicates are counted per intent. The ledger agreed: 25,124 debits for
  24,506 intents with protections off, 24,363 for 24,363 with them on.
- **Failures were tested by making them happen.** Simulator faults, Kafka paused, a debit posted
  with no reply, a payout deleted from the simulator's database, account-service paused for the
  dead-letter path. No mocked rail in any integration test.
- **Unclear outcomes roll forward, never back** (ADR 004). It decided reconciliation, the dispatch
  job and the flags before any code, and no transfer was refunded while its debit might still land.
- **The Phase 2 actions held.** Every story had a design note or a "decided while building"
  section; the full build stayed well under the 10-minute line.

## What was hard

- **Keeping the laptop awake.** The first full load run lost 8 hours to suspend in the middle of
  settling, and a later one lost 34 minutes even with `systemd-inhibit`: GNOME's idle suspend obeys
  only its own inhibitor, and the laptop was on battery. `run.sh` now takes both inhibitors and
  discards a run if the clock jumps. Three attempts were thrown away before two valid runs.
- **Getting k6.** The `latest` image pull hung for 41 minutes and GitHub's release downloads timed
  out. A pinned tag, `grafana/k6:2.4.0`, came through on the third attempt.
- **At-least-once is real.** `OutboxIT` showed a send that timed out during a Kafka outage still
  arriving later, so a publisher that "retries on failure" sends some events twice. Consumers drop
  repeats by `eventId`; notification-service stores the id and the SMS in one transaction.
- **Library details again:**
  - Spring Kafka 4's retry and dead-letter headers (`kafka_original-topic`, `retry_topic-attempts`,
    a 4-byte int) differ from older docs.
  - The simulators crashed on the JRE image: `RandomGenerator.getDefault()` needs `jdk.random`.
  - Postgres reports a lock timeout as SQL state `55P03`, which Spring leaves uncategorised.
- **Scheduled jobs in tests.** Cached test contexts share one database, so one context's
  reconciliation run settled another test's transfers. Scheduled runs are off in tests, and each
  test calls the job itself.
- **CI from outside, again.** A Maven Central 429 failed a run; PR #69 caches dependencies in a way
  that survives a POM change.

## Deliberately left for later

- `RailDispatchJob` sends DEBITED transfers one at a time, about 100 a minute against a faulty rail;
  about 10% of the load was still in flight 15 minutes after each run. None was lost: #73.
  (Done 2026-12-15: in parallel, every transfer settled 6 min 19 s after the load; `docs/metrics.md`.)
- No admin endpoint for flagged transfers; the runbook says how to settle one until Phase 8.
- End-of-day settlement of the clearing accounts with the rails.
- MoMo top-ups (collections into a wallet), though the simulator supports them.
- Idempotency keys on wallet creation and sign-up.
- One-time codes still go to the console, and SMS is simulated behind `SmsSender`.
- The outbox has one sender at a time. The load runs did not show it as a bottleneck; a lock per
  partition is the next step if one does.

## Changes for Phase 4

- Run long measurements plugged in, through `load/run.sh`, which refuses a run the machine slept
  through. Never trust a number from a run you didn't watch finish.
- Pin every image and tool version a script pulls, as `run.sh` does for k6.
- Phase 4 adds coverage gates and security scans to CI: set the gates at the numbers above, so
  they stop a drop rather than demand a jump, and raise transfer-service and simulator-support first.
- Keep the design-note-first habit; the "decided while building" sections answered most of this
  retro.

## Your notes

### Interview questions on Phase 3

Claude drafted these answers from the code, ADR 004, the design notes and the load runs. Check each
one, and rewrite it in your own words once you can say it without looking. The outbox, the advisory
lock and reconciliation are questions 13 to 15 in `docs/retros/phase2.md`.

**1. What is an idempotency key, and how does PayLink make a retry safe?**
A client sends `Idempotency-Key: <uuid>` with `POST /transfers`. If the reply is lost, it sends the
same request with the same key, and PayLink answers with the first transfer instead of making a
second. The key row and the PENDING transfer are inserted in one transaction, keyed by caller and
key, so two requests racing with one key can't both win: the second waits on the primary key, then
finds the row. Same request: the transfer as it stands now, with `Idempotent-Replayed: true`.
Different request with the same key: 422. Still running: 409 with `Retry-After: 1`. Keys last 24
hours. We store the transfer, not the first response, so a retry sees the current state.

**2. What did the load test prove?**
The same 10-minute load (50 users, wallet, MoMo and bank transfers) against rails failing on
purpose (15% errors, 5% timeouts, 10% slow, 5% duplicate callbacks), same seed both times. Clients
retried a request with no answer in 3 s. With retries and idempotency keys off: 618 duplicate
debits, GHS 15,745.36 taken twice, one for each client retry. With them on: 0 from 606 retries. No
transfer failed in either run, and the ledger agreed with the counts. The point: client retries are
normal, and without idempotency every one of them can be a double charge.

**3. Why do rail transfers answer 202, and what are clearing accounts?**
A MoMo or bank payout finishes later, when the rail says so. So the API answers 202 Accepted with
the transfer SENT, not 201 with it done. The wallet is debited at once into `MOMO_CLEARING` or
`GHIPSS_CLEARING`, accounts that hold money on its way to a rail. Paid: the transfer completes and
the money stays there for settlement with the rail. Failed: the debit is reversed back to the
wallet, once. The ledger always balances, and the customer can't spend money already sent.

**4. How do the retry, circuit breaker, bulkhead and time limit work together?**
Each rail call has a 3 s time limit. Timeouts and 5xx are retried up to 3 tries, with a backoff of
200 ms doubling each time plus random jitter, so clients don't all retry at the same moment. 4xx is
never retried: the request is wrong, not the rail. The breaker opens when half of the last 20 calls
fail, stops calls for 30 s, then lets 3 trial calls through. The bulkhead caps concurrent calls (20
MoMo, 10 GhIPSS), so one slow rail can't take every thread. Retries are safe only because the
transfer id is the reference the rail acts on once.

**5. Why MoMo by callback and GhIPSS by polling?**
The simulators copy the two styles rails use: MoMo's API calls you back with the result, and an
interbank system like GhIPSS answers when you ask. A callback is faster but can be lost, faked or sent twice. So callbacks are signed with an
HMAC of the timestamp and body, compared in constant time, refused if over 5 minutes old, and a
repeat changes nothing. A lost one is caught by reconciliation, which asks the rail after 5 minutes.
Polling is simpler and can't be faked, but its cost grows with the number waiting, which the load
test showed: the first status job couldn't keep up.

**6. How does notification-service avoid sending an SMS twice, and what happens when it fails?**
Events arrive at least once. The service writes the event id and the SMS rows in one transaction,
so a repeated event finds its id and sends nothing. If handling fails (account-service down, say),
the event goes to a retry topic, then another, waiting 1 s, 10 s and 60 s, then to a dead-letter
topic. The main topic keeps flowing meanwhile. Unreadable events go straight to dead letters, since
retrying won't help. An admin replays dead letters through `POST /admin/deadletters` once the cause
is fixed. Events over 24 hours old send nothing: a late "money sent" text confuses more than it
helps.

**7. What did the load test find that unit and integration tests didn't?**
Volume. The GhIPSS status job looked at the 50 oldest waiting bank transfers every 15 s. Tests
used a handful, so it was fine; under load the queue grew faster than it drained. It also didn't
skip transfers flagged for an admin, which stay waiting forever, so enough of them would block
everything behind them. Every test passed. Now each round pages through all of them by
`(updated_at, id)` and skips flagged ones. The same run showed the dispatch job's limit (#73).

### My own reflections

- What was new to me:
- What I'd explain differently:
- What felt slow or unclear:
- One habit to keep, one to drop:
