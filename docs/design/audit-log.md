# Audit log of privileged actions (#131)

A compliance officer asks "who approved this customer, and when?" or "who switched the MoMo rail's
failures on during that incident?". Today the answer is in the logs, if they were kept. This puts
it in the service's own database, next to the data the action changed, where it is backed up with it.

## What is audited

| Service | Action (`action`) | Target | Actor |
| --- | --- | --- | --- |
| onboarding-service | `KYC_APPROVE`, `KYC_REJECT` | the sign-up's id | the ADMIN's username |
| account-service | `ACCOUNT_OPEN` | the new account's id (the phone number if it failed) | an ADMIN's username, or the client (`onboarding-service`) |
| momo-simulator, ghipss-simulator | `FAULTS_CHANGE`, `FAULTS_RESET` | the settings after the change | `management-port@<address>` |

- **Partners** are configuration (auth-service's `paylink.auth.partners`), changed by a deploy, not
  an action in the app. Git and the merged PR are their audit trail. An API to manage partners would
  add `PARTNER_*` rows.
- **The fault switch has no login:** it is on the management port, reachable only from the pod's own
  network namespace (`kubectl port-forward` or `exec`). The row records that, and the address the
  request came from; Kubernetes' audit log (#130) can say which person ran the port-forward.
- **Refused attempts** (401, 403) are not rows: the action never started, and the gateway's access
  log has them. A row is an action the service accepted to try.

## The row

```sql
audit_log (id, occurred_at, actor, action, target, outcome, correlation_id, detail)
```

- `outcome`: `SUCCEEDED` or `FAILED`. A failure's `detail` is its error code and message, for
  example an approval that failed because account-service was down (`SERVICE_UNAVAILABLE`).
- `correlation_id`: from the request (`X-Correlation-Id`), so a row leads to the logs of every
  service the action touched.
- **A success is written in the action's own transaction:** the action and its row commit together,
  or neither does. **A failure is written in a new transaction,** after the action's has rolled
  back, so the attempt is still on record.

## Shared code, separate tables

The shape is shared: `libs/common` has `AuditTrail`, auto-configured where a service has a
database, which fills in the actor, the time and the correlation id. Each service still has its own
`audit_log` table, created by its own Flyway migration (the same SQL in each): a service only
touches its own database (CLAUDE.md), and an audit table in another service's database would make
every privileged action depend on that service being up.

## Rows cannot be changed

A trigger refuses every `UPDATE`, `DELETE` and `TRUNCATE` on `audit_log`, whoever runs it.

Why a trigger and not grants: every service connects as `POSTGRES_USER`, which is a superuser, and a
superuser ignores grants. A trigger still applies to it. What a superuser can still do is DDL:
drop the trigger, then change rows. The app never runs DDL outside its Flyway migrations, which are
reviewed. The proper fix is a database user per service, with only `INSERT` and `SELECT` on
`audit_log`, owned by a separate migration user. That belongs with the cluster hardening (#130).

## Not in this story

- Reading the log through an API, or a report. For now: `psql` (`SELECT ... FROM audit_log`).
- Shipping rows to a store outside the cluster (a SIEM). Backups already keep them for 14 days.
- Retention: rows are kept for ever; they are small.
