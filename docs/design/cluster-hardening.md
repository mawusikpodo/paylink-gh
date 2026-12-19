# Cluster hardening (#130)

A bank's reviewer asks: if one pod is taken over, what else can it reach? Before #130 the answer
was "every database". ADR 006 (point 14) already gave the namespace two controls:

- **Pod Security:** the namespace enforces the `restricted` Pod Security Standard.
- **Ingress:** NetworkPolicies deny incoming connections by default; each chart allows its own
  callers.

#130 closes what is left.

## 1. Outgoing connections

The namespace denies egress by default, like ingress. Every pod may still reach DNS (CoreDNS in
`kube-system`, port 53). Each app lists where it connects, in `networkPolicy.egressTo`: another app
(on its `http` port) or a data store. Nothing else is allowed out, the internet included.

Each chart's own policy allows DNS too, not only the namespace's `allow-dns`. The k3d rehearsal
showed why: once an app's policy lists any egress, everything else is denied, DNS included. So,
until the namespace's policy was applied, the new pods couldn't resolve `postgres`.

| App | May connect to |
| --- | --- |
| api-gateway | auth-service, account-service, transfer-service, onboarding-service, redis |
| auth-service | postgres, redis |
| account-service | postgres, auth-service (the keys) |
| transfer-service | postgres, kafka, auth-service, account-service, momo-simulator, ghipss-simulator |
| onboarding-service | postgres, auth-service, account-service |
| notification-service | postgres, kafka, auth-service, account-service |
| momo-simulator | postgres, auth-service, transfer-service (its signed callbacks) |
| ghipss-simulator | postgres, auth-service |
| postgres, redis, kafka, backup-store | nothing (Kafka's controller is on localhost) |
| postgres-backup | postgres, and the bucket: backup-store on k3d, HTTPS out on k3s |

## 2. Each service reaches only its own database

One Postgres serves seven databases, and a NetworkPolicy works per address and port, not per
database. Before #130 every service logged in as the superuser, so a stolen password opened all
seven databases. Now each service has its own login role (`account_service`, and so on):

- Its password is its own, in the Secret `paylink-db-users`.
- `CONNECT` is granted on its own database only; `PUBLIC` loses `CONNECT` everywhere.
- It owns its database's tables, so Flyway keeps working.
- `audit_log` (#131) stays the superuser's: the service may `INSERT` and `SELECT` only, so it can
  neither drop the append-only trigger nor change a row.

A sidecar in the Postgres pod, `roles`, applies this, over Postgres's local socket and as the
superuser. It checks once a minute and changes only what is missing. So:

- a rotated password (the Secret's files change in place) applies without a restart;
- a table made by a new migration moves to its service;
- a new database's `audit_log`, made by the service's own migration, goes back to the superuser
  within a minute.

The backup job and an operator's psql keep using the superuser.

Local development (compose) and the integration tests keep the single superuser. These controls are
about the cluster.

## 3. Read-only root filesystems

Every container in the namespace runs with a read-only root filesystem. Kafka was the exception,
because its image writes its configuration at start. An init container now copies the default
configuration into an `emptyDir`, and that `emptyDir` is mounted over `/opt/kafka/config`.

## 4. Kubernetes audit log

k3s's API server writes an audit log, with the policy in `deploy/cluster/audit-policy.yaml`:

- Secrets, ConfigMaps and tokens are logged at `Metadata` level, so a secret's value never reaches
  the log.
- Changes to RBAC, and exec, attach and port-forward into pods, are logged at `RequestResponse`.
- Other changes are logged at `Metadata`.
- Reads by the system's own components are not logged.

Retention is 30 days, 10 files, 100 MB each (about 1 GB at most). On k3s this is set in
`k3s-config.yaml`. On k3d, `k3d-up.sh` places the same settings in the server container and restarts
it once.

## 5. A read-only support kubeconfig

The ServiceAccount `support` in the namespace `paylink-support` is bound to the built-in `view`
role in `paylink`, plus read access to nodes and namespaces. `view` excludes Secrets, exec and
port-forward. `deploy/scripts/support-kubeconfig.sh` writes `~/.kube/<cluster>-support` with a
token that lasts 8 hours: rerun it for a new one. Nothing is stored long-term.

## Rolling it out to a running cluster

Order matters, because each step would break the next if run first:

1. Make the Secret `paylink-db-users`, before the apps ask for it.
2. Deploy the charts: Postgres gains the sidecar; the apps get their logins and egress rules.
3. Only then deny egress in the namespace (`k3d-up.sh hardening` waits for that on its own).

The k3d rehearsal ran from a branch, `rehearsal/k3s-130`, which was `deploy/k3s` plus this work,
with Argo CD pointed at it. The rolling updates kept the old pods serving throughout.

## How each control is shown

`deploy/scripts/hardening-check.sh` runs against a live cluster and prints one line per check:

- **Network:** a throwaway pod carrying an app's labels tries connections that are allowed and some
  that are denied. Its readiness check always fails, so the app's Service never sends it requests.
- **Database:** each role connects to its own database. A connection to another database is
  refused, and so is dropping `audit_log`'s trigger.
- **Pod Security:** every container has a read-only root, runs as non-root and drops all
  capabilities. A privileged pod is refused.
- **Audit log:** a fresh change appears in the audit log.
- **Support:** the support kubeconfig can read pods, but can't read Secrets, delete a pod or exec.
