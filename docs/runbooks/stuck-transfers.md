# Runbook: stuck and flagged transfers

`ReconciliationJob` in transfer-service runs every 30 s and settles transfers that stopped on their
way (#58, ADR 004 point 9). One instance runs it at a time (a Postgres advisory lock).

## What happens on its own

| Stuck in | For more than | The job | Ends as |
| --- | --- | --- | --- |
| `PENDING` | 1 minute | Posts the debit again with the transfer id. The ledger posts an id once: a debit that landed after a timeout is found, one that never arrived is made now. | `COMPLETED` (wallet), `SENT` (rail), `FAILED` if the ledger refuses |
| `DEBITED` | 10 seconds | Not this job: `RailDispatchJob` sends it ([rail-outage.md](rail-outage.md)) | `SENT` |
| `SENT` | 5 minutes | Asks the rail. The usual cause is a lost MoMo callback. | `COMPLETED`, or `REVERSED` with the wallet credited back |
| `SENT`, rail does not know it | 5 minutes | **Flags it** (`UNKNOWN_TO_RAIL`) | stays `SENT` |
| `SENT`, rail has no result | 30 minutes | **Flags it** (`NO_RAIL_RESULT`) | stays `SENT` |
| `SENT`, rail reports another payout id | 5 minutes | **Flags it** (`RAIL_REFERENCE_MISMATCH`) | stays `SENT` |

A flag never moves money and never changes the status. The job does not look at a flagged
transfer again. Money for it stays in `MOMO_CLEARING` or `GHIPSS_CLEARING`.

## How to see it

- Logs (see [logs.md](logs.md)): `Transfer … flagged for an admin: UNKNOWN_TO_RAIL (…)` at `ERROR`;
  `Stuck transfer … completed on reconciliation`; `Stuck transfer … debited on reconciliation`.

  ```bash
  jq -c 'select(.logger_name | endswith("TransferService")) | select(.message | test("Stuck|flagged"))' transfer.log
  ```

- Metrics: `paylink.reconciliation{stuck_in, outcome}` counts each transfer handled
  (`completed`, `reversed`, `failed`, `sent`, `debited`, `waiting`, `flagged`, `error`);
  `paylink.transfers.flagged` is how many unfinished transfers wait for an admin. Alert when it is
  above 0 (Phase 6).
- Flagged transfers, in `transfer_db`:

  ```sql
  SELECT id, type, status, amount, rail_reference, flag_reason, flagged_at, updated_at
  FROM transfer WHERE flagged_at IS NOT NULL AND status IN ('PENDING', 'DEBITED', 'SENT')
  ORDER BY flagged_at;
  ```

## What to do with a flagged transfer

The question is always: **did the rail pay the customer's recipient?** Ask the rail's operations
desk with the transfer id (our reference) and `rail_reference` (theirs).

1. **Paid.** The transfer should be `COMPLETED`. No money moves in the ledger; the debit already sits
   in the clearing account, which settles with the rail.
2. **Not paid, and the rail confirms it never will be.** The transfer should be `REVERSED` and the
   wallet credited back from the clearing account.
3. **The rail cannot say yet.** Leave it flagged. Note the ticket number with the rail.

There is no admin screen or endpoint for this yet (Phase 8). Until then a fix is a reviewed change by
two people: the status, an outbox row for the event, and for a reversal the posting through
account-service's `/internal/postings` with type `REVERSAL` and the transfer id. Write a postmortem
for each one: a rail losing a payout it accepted is an incident.

## Afterwards

- Several flags with `UNKNOWN_TO_RAIL` at once usually mean the rail lost data, or transfer-service
  points at the wrong rail environment. Check `paylink.rails.*.url` before anything else.
- Many `waiting` outcomes for `SENT` mean the rail is slow to settle; see [rail-outage.md](rail-outage.md).
