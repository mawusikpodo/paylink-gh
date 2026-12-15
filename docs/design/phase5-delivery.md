# Design note: containers and delivery (Phase 5)

- **Status:** Accepted
- **Date:** 2026-12-15
- **Decision record:** [ADR 006](../adr/006-containers-and-delivery.md) (images, hosting, charts, data stores, GitOps)
- **Stories:** #120 to #135

## Goal

A merged PR reaches a k3s cluster with no manual step. One rollback and one database restore are
practised, and the core services also run on OpenShift. Done when #135 shows all three, and v0.5.0 is
deployed by the pipeline.

## From merge to running pod

```mermaid
flowchart LR
    PR([PR merged to main]) --> ci[CI: seven Phase 4 checks]
    ci --> jars[Boot jars<br/>already tested]
    jars --> build[Image job<br/>buildx amd64 + arm64]
    build --> scan{trivy image<br/>HIGH/CRITICAL with fix?}
    scan -- yes --> fail([Fail: nothing pushed])
    scan -- no --> push[Push to GHCR<br/>paylink-app:sha]
    push --> diff{Digest changed?}
    diff -- no --> skip([No deploy for that app])
    diff -- yes --> bump[Commit tag to<br/>deploy/k3s branch]
    bump --> argo[Argo CD sync<br/>chart from main + tags]
    argo --> roll[Rolling update<br/>maxSurge 1, maxUnavailable 0]
    roll --> ready{Readiness probe}
    ready -- passes --> live([New pods take traffic])
    ready -- fails --> old([Old pods keep serving])
    live --> reg[Regression suite<br/>against the cluster]
```

- On a PR, the image job builds and scans but does not push. The scan is a required check (#123).
- On `main`, the same job pushes, then writes `environments/k3s/images.yaml` on `deploy/k3s` with one
  commit per merge, naming the source commit and PR (#129).
- Argo CD runs one Application per app. Each has two sources: `deploy/helm/paylink-app` with
  `deploy/helm/values/<app>.yaml` from `main`, and the tag file from `deploy/k3s`.
- After a sync, the regression workflow runs the release journeys against the public URL (#132).

## Rollback

| What went wrong | Rollback | Time to recover (target) |
| --- | --- | --- |
| A bad image (tests passed, behaviour wrong) | `git revert` the tag commit on `deploy/k3s`; Argo CD rolls the previous image back | under 5 minutes |
| A bad chart or values change | Revert PR on `main` | one CI run, about 10 minutes |
| A bad Flyway migration | Roll forward with a fix; migrations are never edited or undone (CLAUDE.md) | depends on the fix |
| Lost data | Restore the nightly `pg_dump` (runbook `restore.md`, #126) | measured in #126 |

`argocd app rollback` refuses while automated sync is on, so it is not the path. A failed rollout
needs no rollback: with `maxUnavailable: 0`, pods that never pass their readiness probe never take
traffic.

## Environments

| Environment | Runs on | Images | Config and secrets | Used for |
| --- | --- | --- | --- | --- |
| Local jars | Laptop, `regression/run.sh`, `load/run.sh` | none, jars | `deploy/.env` | Debugging, k6 |
| Local compose | Laptop, `docker compose --profile apps` (#122) | GHCR or built locally | `deploy/.env` | Running the whole system without a JDK |
| `kind` | Laptop | Built locally, loaded into kind | Plain Secrets from `deploy/.env` | Trying charts before a PR (#125) |
| k3s | Oracle Always Free Arm VM, 2 OCPU, 12 GB (#124) | GHCR, by Argo CD | Sealed Secrets in Git (#128) | The deployed environment, the gate |
| OpenShift | Red Hat Developer Sandbox (#134) | GHCR | Sealed values applied by hand (the sandbox allows no cluster-wide controllers) | Showing the images run under OpenShift's rules |

## Inside the k3s node

```mermaid
flowchart TB
    internet([Internet]) -->|443| traefik[Traefik + cert-manager]
    traefik -->|api.host| gw[api-gateway]
    traefik -->|login.host| auth[auth-service]
    gw --> acc[account-service]
    gw --> tr[transfer-service]
    gw --> onb[onboarding-service]
    tr --> acc
    tr --> momo[momo-simulator]
    tr --> ghipss[ghipss-simulator]
    subgraph data [paylink-data]
        pg[(Postgres<br/>6 databases)]
        kafka[(Kafka)]
        redis[(Redis)]
    end
    acc & tr & onb & auth & notif[notification-service] --> pg
    tr & notif & acc --> kafka
    gw --> redis
    cron[pg_dump CronJob] --> pg
    cron -->|nightly| os[(Oracle Object Storage)]
```

NetworkPolicies (#130) allow exactly these arrows, plus each app's calls to auth-service for
tokens and JWKS, and deny the rest. The simulators' callbacks to transfer-service are the one call
that goes back up.

## Chart shape (#125)

- `deploy/helm/paylink-app`: Deployment, Service, ConfigMap, HPA (optional), ServiceAccount,
  NetworkPolicy, PodDisruptionBudget (off on one node).
- Values per app: image, port, management port, env, secrets by name, resources, replicas, and
  whether it has a volume (onboarding-service's documents).
- Probes from Actuator on the management port:
  - `startupProbe` on `/actuator/health/liveness`, failing after 5 minutes, since a cold start on 2
    OCPUs is slow;
  - `livenessProbe` on the same endpoint;
  - `readinessProbe` on `/actuator/health/readiness`.

  Boot turns these groups on when it detects Kubernetes. Readiness stays Boot's default, the app's
  own state: adding the database would mark every pod unready at once when Postgres blips, which
  turns a slow database into a full outage. Several services bind Actuator to 127.0.0.1
  (`MANAGEMENT_ADDRESS`), which the kubelet cannot reach, so the chart sets it to `0.0.0.0`.
  NetworkPolicies keep the management port closed to everything but the node.
- Security context on every pod: `runAsNonRoot`, `readOnlyRootFilesystem` with an `emptyDir` on
  `/tmp`, `allowPrivilegeEscalation: false`, capabilities `drop: [ALL]`, `seccompProfile:
  RuntimeDefault`.
- `deploy/helm/paylink-data`: three StatefulSets, their Services, the init script that creates the
  six databases (the same `init-databases.sql` as compose), and the backup CronJob.

## Order of work

1. #120: this note and ADR 006.
2. #121 then #122: images, and compose running them.
3. #123: images built, scanned and pushed in CI; the gate shown with a throwaway PR.
4. #124: the node, hardened. This can run alongside steps 2 and 3, since it needs no code.
5. #125 and #126: charts on `kind`, then on k3s, with the data stores and backups.
6. #127, #128 and #129: HTTPS, sealed secrets, Argo CD. After #129 a merge deploys itself.
7. #130 and #131: hardening, and the audit log.
8. #132 and #133: regression on the cluster, and rollback, restore and upgrade practised.
9. #134: OpenShift. This is the first to slip to a third week, as the plan allows.
10. #135: the gate, v0.5.0 and the retro.

## Risks

| Risk | Sign | Fallback |
| --- | --- | --- |
| Oracle has no Arm capacity in the home region | VM creation fails for days | Retry at quiet hours for a week, then the x86 VPS (ADR 006) |
| 12 GB does not hold everything | Pods `OOMKilled` or `Pending` | Trim simulators, then Kafka heap (ADR 006, point 13); measure with `kubectl top` |
| Slow starts on 2 OCPUs | Probes kill pods during start | Startup probe budget; roll one app at a time |
| Builds are not reproducible | Every app's digest changes on every merge | Fall back to path filters per app (`services/<app>`, `libs/`, parent POM) |
| Developer Sandbox terms change | Signup refused or no pull from GHCR | Record it in `docs/deploy.md`; try OpenShift Local (CRC) on the laptop |

## Out of scope

- High availability: a second node, Postgres replicas, Kafka with three brokers.
- mTLS between services (Linkerd), unless time is left at the end of #130.
- Observability: Prometheus, Grafana and alerts come in Phase 6. This phase only keeps the
  Actuator endpoints ready for them.
- Gateway API instead of Ingress.
