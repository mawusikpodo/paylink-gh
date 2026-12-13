# Runbook: SMS not sent, dead letters waiting

notification-service reads `transfer-events` and texts the customer when a transfer completes or is
reversed ([design note](../design/notifications.md)). It needs account-service for the phone number.
An event it cannot handle goes through three retry topics (waits of 1 s, 10 s and 60 s), then to the
dead-letter topic `transfer-events-dlt`, where it waits for a person.

## What happens on its own

- **Transfers are not affected.** Money moves whether or not the SMS goes.
- account-service or auth-service down for under about a minute: the retries cover it; the SMS is
  only late.
- Down for longer: each event that arrives meanwhile is dead-lettered after its 4th attempt. Events
  behind it on the main topic are not held up.
- An event that can never succeed goes to the dead-letter topic at once, without retries:
  - an unreadable event (not JSON, or a `schemaVersion` this build does not read);
  - an account with no customer behind it (account-service answers 404).
- An event repeated by Kafka or the outbox sends nothing the second time (`processed_event`).
- An event older than 24 hours sends nothing (`paylink.notifications.max-age`).

## How to see it

- Logs: one ERROR line per dead letter, with the transfer id and the reason:
  `Transfer event for transfer … dead-lettered at transfer-events-dlt-…: …`.

  ```bash
  jq -c 'select(.logger_name | endswith("TransferEventListener")) | select(.level == "ERROR")' notification.log
  ```

- Metrics: `paylink.notifications.dead_letters` (count of arrivals), `paylink.notifications.sent{kind}`,
  `paylink.notifications.skipped{reason}` (`duplicate`, `too_old`).
- How many wait, on the management port (localhost only):

  ```bash
  curl -s localhost:8184/admin/deadletters
  # {"waiting":3}
  ```

- Kafka UI (localhost:8090), topic `transfer-events-dlt`. The headers say why:
  `kafka_exception-cause-fqcn`, `kafka_exception-message`, and `retry_topic-attempts` (attempts made + 1).

- What was sent for a transfer, in `notification_db` (numbers masked):

  ```sql
  SELECT kind, account_id, masked_phone, text, sent_at FROM sms_message WHERE transfer_id = '…';
  ```

## What to do

1. Read the reason (log line or header).
   - `ContactUnavailableException`: account-service or auth-service was down or slow. Check that
     they are healthy now.
   - `NoContactException`: the event names an account with no customer. That is a bug in whatever
     wrote the event; it will fail again. Raise it with the transfer-service owners.
   - `UnreadableEventException`, schema version: a newer transfer-service sends events this build
     cannot read. Deploy the notification-service that reads them, then replay.
2. Replay once the cause is fixed:

   ```bash
   curl -s -X POST localhost:8184/admin/deadletters
   # {"replayed":3,"failed":0}
   ```

   It handles every dead letter that arrived before the call, from where the last replay stopped,
   and sends each SMS at most once. An event that fails again goes back on the dead-letter topic for
   the next replay and counts in `failed`. Replaying twice is safe.
3. If `failed` stays above zero for a `NoContactException` or a bug you cannot fix now, leave those
   dead letters: they wait, and each replay counts them again. Note it in the incident.

In Kubernetes (Phase 6) the management port is not exposed; use `kubectl port-forward` to the pod's
port 8184.
