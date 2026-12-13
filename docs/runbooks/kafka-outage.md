# Runbook: Kafka is down, or transfer events are late

transfer-service writes every transfer status change to its `outbox` table, in the same transaction
as the change. `OutboxPublisher` sends unsent rows to the topic `transfer-events` every 500 ms,
oldest first, and marks them sent (#56, [transfer-events.md](../api/transfer-events.md)).

## What happens on its own

- **Transfers are not affected.** Nothing in a transfer waits for Kafka.
- Events wait in the outbox. A round stops at the first event Kafka does not take, within about
  10 s, and the next round starts again from that event, so order is kept.
- When Kafka is back, the backlog goes out at up to 100 events a round, one round after another.
  Some events may be sent twice; consumers drop repeats by `eventId`.
- Only one instance sends at a time (a Postgres advisory lock), so a second instance does not
  help or hurt.

## How to see it

- Logs (see [logs.md](logs.md)): one warning when it starts,
  `Kafka did not take outbox row … ; transfer events wait in the outbox`, and one line when it ends,
  `Kafka takes transfer events again; sending the outbox`. Not one line per event.

  ```bash
  jq -c 'select(.logger_name | endswith("OutboxPublisher"))' transfer.log
  ```

- The backlog, in `transfer_db`:

  ```sql
  SELECT count(*) AS waiting, min(created_at) AS oldest
  FROM outbox WHERE sent_at IS NULL;
  ```

- Metrics: `paylink.outbox.pending` (rows waiting), `paylink.outbox.oldest.age` (seconds the oldest
  has waited), `paylink.outbox.published` and `paylink.outbox.send.failures`. Alert on
  `oldest.age` above 60 s (Phase 6).

## What to do

1. Check Kafka: `docker compose -f deploy/docker-compose.yml ps kafka`, or Kafka UI on
   `localhost:8090`. Restart it if it is down. Nothing in transfer-service needs restarting.
2. If Kafka is up but the backlog still grows, look at the publisher's warning for the reason:
   - `UnknownTopicOrPartitionException`: the topic is missing and could not be created (topic
     creation turned off on the cluster). Create `transfer-events` with 3 partitions.
   - Authorisation or serialisation errors: a configuration change. Roll it back.
3. If one row can never be sent (its warning names the same row every time), the whole outbox is
   blocked behind it, by design, because skipping it would break the order. Find it:

   ```sql
   SELECT id, aggregate_id, payload FROM outbox WHERE sent_at IS NULL ORDER BY id LIMIT 1;
   ```

   Fix the cause rather than the row. Marking it sent by hand loses that event for every consumer;
   do it only with the consumers' owners agreeing, and write a postmortem.

## Afterwards

- Sent rows are deleted after 7 days (hourly job). Unsent rows are never deleted, whatever their age.
- If the outage was long, tell notification-service's owners: its SMS went out late, all at once.
