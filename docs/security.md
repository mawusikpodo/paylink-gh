# Security findings

Every finding from a scan of PayLink, from the Phase 4 baseline on: what it is, how serious, and
what was done about it. Rules and tools: [ADR 005](adr/005-test-strategy-and-secure-pipeline.md).

## Service levels

Counted from the day a finding is first seen.

| Severity | Fix within | If no fix exists |
| --- | --- | --- |
| Critical | 7 days | Mitigate if the code path is reachable; accept with a reason and a review date |
| High | 30 days | As above |
| Medium | 90 days | As above |
| Low | Next dependency update | Accept |

An accepted finding is listed here and in `.trivyignore.yaml` (or `.gitleaks.toml`) with its reason
and an expiry date. When the date passes, the build fails again until the finding is fixed or
reviewed.

## How the baseline was taken (#81)

Taken on 2026-12-14 on `main` at cd92043, before any scan gate, with pinned tools whose
downloads were checked against their published SHA-256:

| Scan | Tool | What was scanned | Findings |
| --- | --- | --- | --- |
| Dependencies | Trivy 0.77.0 (`rootfs --scanners vuln`) | The 8 Spring Boot jars (each about 105 libraries) and simulator-support's jar | 6 unique (3 high, 2 medium, 1 low), all in two services |
| Dependencies (portal) | Trivy 0.77.0 (`fs`) | A lock file resolved for `@redocly/cli@2.91.0`, the only npm package `docs/portal` runs (it ships bundled, with no npm dependencies) | 0 |
| Secrets | gitleaks 8.30.1 (`git`) | All 47 commits on every local branch | 6, all false positives, allowed in `.gitleaks.toml` (below) |
| Secrets | GitHub secret scanning, push protection on | The repository | 0 open alerts |
| Static analysis | CodeQL 2.x (`security-extended`, action v4.39) | Java compiled with Maven; the repo's JavaScript (portal build, k6 script). First run on #83's PR, on `main` as it stood (ba6ae6c) | 3 Java alerts (1 high, 2 medium), 0 JavaScript; below |

Trivy reads the libraries nested in each Boot jar (107 packages found in account-service's jar,
104 of them under `BOOT-INF/lib`), so the versions checked are the ones that would run.

Local files that git ignores hold real development secrets on purpose: `deploy/.env`,
`deploy/secrets/`, and tokens saved by the Phase 3 load runs in `load/.work/`. A scan of the
working directory finds them (258 hits); none is tracked, and CI scans commits only.

## Findings

Severity follows Trivy (the GitHub advisory database's rating). Days to fix count from the
baseline.

| Id | Severity | Package (version) | Modules | Found | Status | Fixed / accepted | Note |
| --- | --- | --- | --- | --- | --- | --- | --- |
| CVE-2026-106451 | High | at.yawk.lz4:lz4-java (1.11.2) | transfer-service, notification-service | 2026-12-14 | Fixed | 2026-12-14 (0 days) | Code execution through an insecure temp file. Fixed by pinning lz4-java 1.11.4 over kafka-clients' version in the parent POM (#84) |
| CVE-2026-93451 | High | org.xerial.snappy:snappy-java (1.1.10.7) | transfer-service, notification-service | 2026-12-14 | Fixed | 2026-12-14 (0 days) | Buffer overflow on malformed compressed input. Fixed by pinning snappy-java 1.1.10.12 over kafka-clients' version in the parent POM (#84) |
| CVE-2026-108106 | High | org.xerial.snappy:snappy-java (1.1.10.7) | transfer-service, notification-service | 2026-12-14 | Fixed | 2026-12-14 (0 days) | Denial of service through unbounded allocation. Fixed by pinning snappy-java 1.1.10.12 over kafka-clients' version in the parent POM (#84) |
| CVE-2026-106450 | Medium | at.yawk.lz4:lz4-java (1.11.2) | transfer-service, notification-service | 2026-12-14 | Fixed | 2026-12-14 (0 days) | Denial of service through excessive memory allocation. Fixed by pinning lz4-java 1.11.4 over kafka-clients' version in the parent POM (#84) |
| CVE-2026-116590 | Medium | org.xerial.snappy:snappy-java (1.1.10.7) | transfer-service, notification-service | 2026-12-14 | Fixed | 2026-12-14 (0 days) | Denial of service through an out-of-bounds read. Fixed by pinning snappy-java 1.1.10.12 over kafka-clients' version in the parent POM (#84) |
| CVE-2026-106449 | Low | at.yawk.lz4:lz4-java (1.11.2) | transfer-service, notification-service | 2026-12-14 | Fixed | 2026-12-14 (0 days) | Denial of service through stack exhaustion. Fixed by pinning lz4-java 1.11.4 over kafka-clients' version in the parent POM (#84) |

**How reachable:** PayLink configures no Kafka compression, so `transfer-events` batches are sent
uncompressed and these libraries decompress nothing in normal running. A batch compressed by
someone else with write access to the topic would reach them in notification-service. Low
exposure, but each had a fix, so each was fixed rather than accepted.

**The fix (#84):** both libraries come from `kafka-clients` 4.4.0 and no BOM manages them, so the
parent POM pins lz4-java 1.11.4 and snappy-java 1.1.10.12 (the newest patch on each line Kafka
already uses). `KafkaCompressionLibrariesTest` compresses and reads back a record batch with each
codec through kafka-clients, so a compressed batch still works. Remove the pins once a
kafka-clients release ships fixed versions. Rescan on 2026-12-14: 0 findings in all 9 jars.

### Secret-scan findings allowed as false positives

| Rule | Where | Why it is not a secret |
| --- | --- | --- |
| generic-api-key | `docs/portal/index.html` (3 commits) | `Idempotency-Key` header values in the sample requests: random UUIDs a client makes up per request |
| generic-api-key | `OtpCodesTest`, onboarding `Containers`, gateway `Services` (test code) | The test-only OTP HMAC key, a counting pattern (`0011…eeff`) used only in tests. Real keys are generated by `deploy/scripts/dev-secrets.sh` into ignored files |
| generic-api-key | `deploy/sealed/<env>/*.yaml` (#128) | Sealed Secrets ciphertext: encrypted with the cluster's public key, so only that cluster's controller can open it. Allowed only in the ciphertext's shape (`Ag` and 600+ base64 characters) |

Each allowance in `.gitleaks.toml` is that exact value or pattern, and nothing else.

**Corrected in #128:** until then the first two allowances also named their paths (`docs/portal/`,
`/src/test/`). gitleaks skips any file matching a global allowlist's `paths` before checking
anything else, whatever `condition = "AND"` says. So every secret in those folders went unreported,
not just the two harmless values. That was shown by planting a GitHub token in each: reported
elsewhere, missed there. The allowances are now patterns only, and the same test finds the token
in all three places. The whole history, rescanned without the path exemptions, has no findings:
nothing had been hidden.

### CodeQL baseline (#83)

| Rule | Severity (score) | Where | Found | Status | Fixed / dismissed | Note |
| --- | --- | --- | --- | --- | --- | --- |
| java/spring-disabled-csrf-protection | High (8.8) | `libs/common` `PayLinkResourceServer` | 2026-12-14 | To dismiss as false positive once `main` is analyzed | | Every chain built from it is stateless (`SessionCreationPolicy.STATELESS`) and authenticates by bearer token in the `Authorization` header; no service sets a cookie, so a browser can't be made to send credentials. auth-service's login form, the one cookie session, is a separate chain (`defaultChain`) with CSRF protection on. Review if any API ever accepts a cookie |
| java/log-injection | Medium (6.1) | api-gateway `RequestLogFilter` | 2026-12-14 | Fixed | 2026-12-14 (0 days) | The request line's method and path were logged as sent. Not exploitable today (Tomcat refuses raw line breaks; logs are JSON), but anything outside printable ASCII now becomes `_` (`RequestLogFilterTest`) |
| java/relative-path-command | Medium (5.4) | account-service `KongRouteIT` (test code) | 2026-12-14 | Fixed | 2026-12-14 (0 days) | A test ran `bash` from `PATH`; now `/bin/bash` |


## Audit log of privileged actions (#131)

Who did what, recorded in the service's own database (`docs/design/audit-log.md`).

| Service | Actions | Actor |
| --- | --- | --- |
| onboarding-service | `KYC_APPROVE`, `KYC_REJECT` | the ADMIN |
| account-service | `ACCOUNT_OPEN` | the ADMIN, or `onboarding-service` |
| momo-simulator, ghipss-simulator | `FAULTS_CHANGE`, `FAULTS_RESET` | `management-port@<address>` (the port has no login) |

- Each row has the time, the target, the outcome (`SUCCEEDED` or `FAILED`, with the error), and
  the request's correlation id.
- A success commits with the action; a failure is written on its own, so refused attempts stay on
  record.
- A trigger refuses `UPDATE`, `DELETE` and `TRUNCATE` on `audit_log` for every user, including the
  superuser the services connect as. Tested in `AuditTableIT`.
- On the cluster, since #130, each service logs in as its own role, with only `INSERT` and `SELECT`
  on `audit_log`. The table and its trigger stay the superuser's, so a service can't drop the
  trigger either (`hardening-check.sh` tries). Local development still uses the one superuser.
- Read it with psql, for example on k3d:
  ```bash
  kubectl -n paylink exec postgres-0 -- sh -c 'psql -U "$POSTGRES_USER" -d onboarding_db -c "
    SELECT occurred_at, actor, action, target, outcome, detail FROM audit_log ORDER BY id DESC LIMIT 20"'
  ```

## Cluster (#130)

What one compromised pod can reach, and how each control was checked. Design:
`docs/design/cluster-hardening.md`. `deploy/scripts/hardening-check.sh` repeats every check against
a live cluster: 51 checks, all passing on k3d on 2026-12-19.

| Control | What it does | How it was checked |
| --- | --- | --- |
| NetworkPolicies, incoming | The namespace denies by default; each app lists its callers (only Traefik reaches the gateway and the login) | Probe pods with an app's labels: refused where not listed |
| NetworkPolicies, outgoing | The namespace denies by default; each app lists where it connects; DNS allowed. Nothing reaches the internet or the Kubernetes API | As notification-service: Postgres, Kafka, auth-service, account-service allowed; Redis, transfer-service, momo-simulator, the API server and 1.1.1.1 refused. As api-gateway: Postgres and Kafka refused |
| A database login per service | Seven roles, each with `CONNECT` on its own database only; it owns its tables, not `audit_log` | Each role into its own database: works. Into the next one: "no CONNECT privilege". `UPDATE audit_log` and `DROP TRIGGER`: refused |
| Pod Security Standard `restricted` | Enforced on the namespace: non-root, no privilege escalation, all capabilities dropped, seccomp | A privileged pod: refused at admission |
| Read-only root filesystems | Every container, Kafka included since #130 (its configuration copied into an `emptyDir`) | All 14 containers checked: read-only root, non-root, `ALL` dropped |
| Kubernetes audit log | The API server logs changes (who, what, when), exec and port-forward in full, Secrets as metadata only. Kept 30 days, 10 files of 100 MB at most. The system's own reads and status reports are not logged, so a quiet cluster writes nothing | A ConfigMap made and deleted: both in the log, with the admin's name |
| The regression Job (#132) | Runs the suite after each deploy. It may read Deployments, pods and their logs in `paylink`, and reach only DNS, Traefik, account-service, the API server, Pebble (k3d) and GitHub (HTTPS, for the commit status). Its token may only write commit statuses | Its run on k3d: passed in 68 s; an invalid token was refused by GitHub (401), and the suite's result stood |
| Read-only support access | ServiceAccount `support`: Kubernetes' `view` in `paylink`, plus nodes and namespaces. Tokens last at most 24 hours (`support-kubeconfig.sh`) | Lists pods and reads logs. Reading Secrets, deleting a pod, scaling and exec: Forbidden |

Not covered:
- **Traffic is not encrypted inside the cluster.** Pod-to-pod traffic is plain HTTP and Postgres
  without TLS; a service mesh, or TLS per connection, would add it.
- **The policies are as good as k3s's policy controller.** It is kube-router, built into k3s.
- **The audit log stays on the node.** Nothing ships it elsewhere yet, so someone who controls the
  node can edit it.
- **Local development is not hardened.** Compose and the tests use one Postgres superuser and no
  policies.

