# Runbook: a payment rail is down or slow

MoMo and GhIPSS are called through protections (#55, `RailGuards` in transfer-service): a 3 s time
limit, up to 3 tries on timeouts and 5xx (same reference, so never paid twice), a bulkhead
(20 calls at once to MoMo, 10 to GhIPSS) and a circuit breaker that opens at 50% failures over the
last 20 calls.

## What happens on its own

- A customer's MoMo or bank transfer that cannot reach its rail is still accepted: `202` with
  status `DEBITED`. The money waits in `MOMO_CLEARING` or `GHIPSS_CLEARING`.
- While the breaker is open, calls to that rail are refused at once (no waiting), for 30 s; then 3
  trial calls decide whether it closes.
- `RailDispatchJob` sends `DEBITED` transfers older than 10 s every 5 s, as soon as the breaker
  lets calls through. Nothing needs doing by hand when the rail comes back.

## How to see it

- Logs (see [logs.md](logs.md)): `Circuit breaker ghipss: CLOSED_TO_OPEN`, then `OPEN_TO_HALF_OPEN`
  and `HALF_OPEN_TO_CLOSED`; `Transfer … stays DEBITED, GhIPSS gave no clear answer`;
  `Dispatched transfer … to ghipss: SENT`.

  ```bash
  jq -c 'select(.logger_name | endswith("RailGuards"))' transfer.log
  ```

- Transfers waiting, per rail:

  ```sql
  SELECT type, count(*), min(updated_at) AS oldest
  FROM transfer WHERE status = 'DEBITED' AND type IN ('MOMO', 'BANK') GROUP BY type;
  ```

- Metrics (Micrometer, tagged `name=momo|ghipss`): `resilience4j.circuitbreaker.state`,
  `resilience4j.circuitbreaker.not.permitted.calls`, `resilience4j.retry.calls` (by `kind`),
  `resilience4j.bulkhead.available.concurrent.calls`, `resilience4j.timelimiter.calls`, and
  `paylink.rails.dispatch` by `rail` and `outcome`. They reach Prometheus with the observability
  phase; until then they are in the logs' story above.

## When to act

- `DEBITED` transfers older than an hour while the breaker is closed: the dispatch job is failing
  on them. Search the logs for `Could not dispatch transfer <id>`.
- A `SENT` bank transfer GhIPSS does not know (`GhIPSS does not know SENT bank transfer`): do not
  reverse it by hand; reconciliation (#58) flags it for an admin.
- Never set `PAYLINK_PROTECTIONS_ENABLED=false` outside a measurement run: it turns off retries
  and idempotency keys.
