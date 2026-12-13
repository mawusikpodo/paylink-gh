# Design note: notification-service (#57)

**Decision:** a new `notification-service` (port 8084, `notification_db`, management port 8184 on
localhost) consumes `transfer-events` and sends a short SMS through a simulated sender when money
leaves or reaches a customer's wallet. It keeps the ids of events it has handled, so a repeated event
sends nothing. Failures go through retry topics to a dead-letter topic, and an admin endpoint replays
the dead letters.

## Which events send what

| Event | To | Text (example) |
|---|---|---|
| `COMPLETED` | the sender (owner of `sourceAccountId`) | `PayLink: GHS 50.00 sent. Ref 5D2F9A7C.` |
| `COMPLETED`, `WALLET` | the recipient (owner of `destinationAccountId`) | `PayLink: GHS 50.00 received. Ref 5D2F9A7C.` |
| `REVERSED` | the sender | `PayLink: GHS 50.00 could not be paid and is back in your wallet. Ref 5D2F9A7C.` |
| anything else | nobody | |

`FAILED` sends nothing: the customer got the refusal in the API answer. A MoMo or bank recipient is
not a PayLink customer; their operator tells them. The reference is the first 8 characters of the
transfer id, enough to find it in the app; no names, no balance, no other party.

## Where the phone number comes from

The event carries no phone numbers (`docs/api/transfer-events.md`). notification-service asks
account-service for each message:

- `GET /internal/accounts/{id}/contact` → `{accountId, phoneNumber}`, scope `accounts.contact`.
  404 for an unknown account or one with no customer (system accounts).
- notification-service gets its token with Client Credentials as a new auth-service client,
  `notification-service`, scope `accounts.contact` only. Secret `NOTIFICATION_SERVICE_CLIENT_SECRET`
  from `deploy/scripts/dev-secrets.sh`.

The recipient of a wallet transfer is not in the event either. The event gains
`destinationAccountId`: the wallet id for `WALLET` transfers, `null` otherwise. It is an internal id,
like `sourceAccountId`; a phone number or bank account still never appears. Adding a field is allowed
within version 1 (`docs/api/transfer-events.md`, "Versions"), so `schemaVersion` stays 1. The other
option, asking transfer-service for the transfer, would need a new scope and a second call per
message for the same id.

## Exactly one SMS per event and recipient

```mermaid
sequenceDiagram
    participant K as transfer-events
    participant N as notification-service
    participant A as account-service
    participant DB as notification_db
    K->>N: event (eventId)
    N->>DB: eventId handled before?
    alt yes
        N-->>K: done, nothing sent
    else no
        N->>A: contact for each recipient
        N->>DB: one transaction: processed_event(eventId) + message rows
        N-->>K: done
    end
```

- `processed_event` has the event id as primary key. The SMS rows and the event id are written in
  one transaction, so either both exist or neither does: a redelivered event finds its id and sends
  nothing; a crash before the commit leaves neither, and the redelivery sends.
- The simulated sender is that table plus a log line. A real SMS gateway is called outside the
  database; it then gets `eventId` + recipient as its idempotency key, so a crash between the call and
  the commit does not send twice either.

## Failures, retries and the dead-letter topic

Spring Kafka retry topics (non-blocking): a failed event goes to `transfer-events-retry-0`, then
`-retry-1`, then `-retry-2` (waits of 1 s, 10 s, 60 s), then `transfer-events-dlt`. The main topic keeps
flowing meanwhile. Topics are named by index, not by wait, so tests can use shorter waits on the same
names.

| Failure | Retried? |
|---|---|
| account-service down or slow, no token from auth-service | yes, then dead letter |
| unreadable JSON, an unknown `schemaVersion`, an account with no contact (404) | no: straight to the dead-letter topic, a retry cannot fix it |

Order between a transfer's events is not kept through the retry topics. It does not matter here: only
`COMPLETED` and `REVERSED` send anything, and a transfer reaches one of them once.

The dead-letter record keeps the original key, value and headers, plus Spring's headers: the error
(`kafka_exception-cause-fqcn`, `kafka_exception-message`), the first topic (`kafka_original-topic`) and
the attempts (`retry_topic-attempts`, which holds the next attempt's number).

## Replay tool

`POST /admin/deadletters` on the management port (8184, localhost only), like the simulators' `/admin/faults`:
reads the dead-letter topic from where the last replay stopped (consumer group
`notification-service-replay`) up to its end at the time of the call, and handles each event again
with the same code. Events that now succeed are counted `replayed`; those that fail again are written
back to the dead-letter topic and counted `failed`. The answer lists both counts. `GET` shows how many
dead letters wait. Runbook: [notification-dead-letters.md](../runbooks/notification-dead-letters.md).

It handles them in place rather than publishing them back to `transfer-events`, so other consumers
of that topic never see them a second time.

## Personal data

- notification_db keeps the event id, the account id and the **masked** number (`+233*****4567`)
  of each message sent, and the text. Not the full number: the provider has it; we need only enough
  to answer "did you send it?".
- Logs mask every phone number the same way; a test scans the logs of a run for the full numbers
  (as `PersonalDataLogIT` does for onboarding).

## Metrics

`paylink.notifications.sent{kind}` (sent, received, returned), `paylink.notifications.skipped`
(duplicates), and Spring Kafka's listener metrics. Dead letters: `paylink.notifications.dead_letters`.

## Tests

- Unit: which event sends what, the text, masking.
- Integration (Testcontainers Kafka and Postgres, real auth-service and account-service jars):
  events published to the topic produce the right SMS; a repeated event sends nothing; account-service
  down sends the event through the retries and on to the dead-letter topic; a bad event goes straight
  there; the replay sends it once account-service is back; logs hold no full number.
- End to end: a wallet transfer through the real transfer-service jar gives the sender and the
  recipient one SMS each.

## Out of scope

- Real SMS (Hubtel, mNotify, Twilio): a `SmsSender` interface with the simulated one behind it.
- Push notifications to the apps (Phase 9) and one-time codes for onboarding, which still go to the
  console.
- Customer preferences (opting out, language).
