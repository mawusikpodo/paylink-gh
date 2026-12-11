# Runbook: reading logs and following a request

Every PayLink service writes one JSON object per line to standard output (Logstash format). Each
line logged while handling a request has a `correlationId` field. The same ID is returned to the
caller in the `X-Correlation-Id` response header and passed on to every service the request calls.

## Follow one request

1. Get the ID: from the caller (the response header), or from any log line of the request. To find
   a request without its ID, start at the gateway: it writes one line per request with `method`,
   `path`, `status` and `durationMs` as fields, e.g. failed transfers in the last hour:

   ```bash
   docker logs --since 1h <gateway> 2>&1 \
     | jq -c 'select(.path == "/api/v1/transfers" and .status >= 400) | {correlationId, status, durationMs}'
   ```

2. Search every service's logs for it:

   ```bash
   # services started with spring-boot:run, output saved to files
   jq -c 'select(.correlationId == "3f1c2a9e-7b4d-4e8a-9c21-7d4e5f6a8b90")' gateway.log transfer.log account.log

   # a container
   docker logs <container> 2>&1 | jq -c 'select(.correlationId == "…")'
   ```

3. Read the lines in `@timestamp` order. `logger_name` says which class wrote each one.

## Read logs as text while developing

```bash
./mvnw -pl services/account-service spring-boot:run | jq -r '"\(.["@timestamp"]) \(.level) [\(.correlationId // "-")] \(.message)"'
```

`LOG_FORMAT` picks another JSON layout (`ecs` or `gelf`) if a log platform needs it.

## Rules for the ID

- A caller may send its own `X-Correlation-Id`. It is kept only when it is 1 to 64 letters, digits
  or dashes. Anything else is replaced by a new UUID, so nobody can inject text into the logs.
- Work outside a request (the nightly reconciliation job) has no correlation ID.
- Kafka messages will carry it as a header from Phase 3.

## What must never be in a log line

Passwords, tokens, OTPs, Ghana Card numbers, dates of birth, full names and phone numbers. Log ids
(account, transfer, customer), codes and amounts instead.
