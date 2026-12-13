# Transfer events (`transfer-events`)

transfer-service publishes one event to the Kafka topic `transfer-events` each time a transfer is
created or changes status. Consumers use it to react to transfers without calling transfer-service:
notification-service (#57) and, later, the web and Android apps' push notifications.

- **Schema:** [`transfer-events.v1.schema.json`](transfer-events.v1.schema.json) (JSON Schema
  2020-12). `TransferEventsTest` fails the build if the events and the schema disagree.
- **Design:** [ADR 004](../adr/004-rails-and-idempotency.md), point 8, and
  [the Phase 3 design note](../design/phase3-rails.md#events-56-57).

## The event

```json
{
  "eventId": "0b8e4a8e-3f7a-4a51-9a39-1c1f4b0e6d2a",
  "eventType": "TransferStatusChanged",
  "schemaVersion": 1,
  "transferId": "5d2f9a7c-41b6-4e0e-8f43-2a8f7c1d9e10",
  "type": "MOMO",
  "status": "COMPLETED",
  "previousStatus": "SENT",
  "sourceAccountId": "3f6c2b1a-9d84-4c7e-a5f0-6e2d1b8c4a97",
  "destinationAccountId": null,
  "amount": "150.00",
  "currency": "GHS",
  "occurredAt": "2026-12-13T10:15:30.123456Z"
}
```

| Field | Meaning |
| --- | --- |
| `eventId` | Unique per event. Keep the ids you have processed: the same event can arrive twice. |
| `eventType`, `schemaVersion` | `TransferStatusChanged`, version 1. Check both before reading the rest. |
| `transferId` | The transfer. Also the Kafka key. `GET /api/v1/transfers/{id}` has the full transfer. |
| `type` | `WALLET`, `MOMO` or `BANK`. |
| `status`, `previousStatus` | The status it moved to and from. `previousStatus` is `null` when the transfer was created (`PENDING`). |
| `sourceAccountId` | The wallet debited. |
| `destinationAccountId` | The wallet credited, for a `WALLET` transfer; `null` for `MOMO` and `BANK`. Added 2026-12-13 (#57), still version 1. |
| `amount`, `currency` | A decimal string with two places, never a JSON number; always `GHS`. |
| `occurredAt` | When the status changed, UTC, ISO 8601. |

A MoMo number or bank account is left out on purpose: fewer copies of personal data; a consumer that
needs it asks transfer-service. A wallet is named only by its internal id.

The statuses a transfer goes through, each one an event:

| Transfer | Events |
| --- | --- |
| Wallet to wallet | `PENDING` → `DEBITED` → `SENT` → `COMPLETED`, all at once |
| Refused (funds, limits, account) | `PENDING` → `FAILED` |
| MoMo or bank, paid | `PENDING` → `DEBITED` → `SENT` → `COMPLETED` |
| MoMo or bank, failed by the rail after it accepted | `PENDING` → `DEBITED` → `SENT` → `REVERSED` |
| Bank, refused at once (unknown or closed account) | `PENDING` → `DEBITED` → `REVERSED` |
| Rail down | stops at `DEBITED` until the dispatch job sends it, then as above |

## Kafka record

- **Key:** the transfer id. One transfer's events are always in one partition.
- **Value:** the JSON above, UTF-8.
- **Header `X-Correlation-Id`:** the ID of the request that made the change, the same as in the
  logs ([runbook](../runbooks/logs.md)). Missing when a scheduled job made the change: the dispatch
  job, the GhIPSS status job and, later, reconciliation.
- **Topic:** 3 partitions. transfer-service creates it when it first reaches Kafka.

## Guarantees

- **Every status change is published.** The event is written to an outbox table in the same
  database transaction as the change, so neither exists without the other.
- **At least once.** An event can arrive twice, for example when Kafka stored it but its reply was
  lost. Drop events whose `eventId` you have already processed.
- **In order per transfer.** After dropping repeats, one transfer's events arrive in the order its
  status changed. There is no order between different transfers.
- **Late while Kafka is down.** Transfers keep working; events wait in the outbox and are sent in
  order when Kafka is back. Watch `paylink.outbox.oldest.age` ([runbook](../runbooks/kafka-outage.md)).

## Versions

A version may gain fields without changing its number, so consumers ignore fields they do not know.
A new version (`schemaVersion` 2, schema file `transfer-events.v2.schema.json`) is needed to remove
or rename a field, change a field's type or meaning, or add a status. Then transfer-service
publishes both versions, version 2 on `transfer-events.v2`, until every consumer has moved, with
the notice periods of the [deprecation policy](deprecation-policy.md).
