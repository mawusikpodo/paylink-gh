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
    bump --> argo[Argo CD sync<br/>deploy/k3s: main + tags]
    argo --> roll[Rolling update<br/>maxSurge 1, maxUnavailable 0]
    roll --> ready{Readiness probe}
    ready -- passes --> live([New pods take traffic])
    ready -- fails --> old([Old pods keep serving])
    live --> reg[Regression suite<br/>against the cluster]
```

- On a PR, the image job builds and scans but does not push. The scan is a required check (#123).
- On `main`, the same job pushes, then writes `environments/k3s/images.yaml` on `deploy/k3s` with one
  commit per merge, naming the source commit and PR (#129).
- Argo CD runs one Application per app. Each reads `deploy/helm/paylink-app`, its values and the
  tag file from `deploy/k3s`, which CI keeps as `main` plus the tags (#129: Argo CD refuses two
  revisions of one repository).
- After a sync, the regression workflow runs the release journeys against the public URL (#132).

## Rollback

| What went wrong | Rollback | Time to recover (target) |
| --- | --- | --- |
| A bad image (tests passed, behaviour wrong) | The "Roll back" workflow puts the app's previous tag on `deploy/k3s`; Argo CD rolls it in (#129) | under 5 minutes (81 to 85 s on k3d) |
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
| k3d (k3s in Docker) | Laptop, `deploy/scripts/k3d-up.sh` | Built locally, imported | Plain Secrets from `deploy/.env` | Trying charts before a PR; regression and rollout tests (#125) |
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

## Images (#121)

`deploy/docker/Dockerfile`, one for all eight apps; `deploy/scripts/build-images.sh` builds them.

### Decided while building (#121)

- **The build context is the module's `target/` directory**, filtered to the jar by
  `Dockerfile.dockerignore`. Docker receives one file, not the repository.
- **No `RUN` in the final stage** (changed by #123, below). Layers are extracted in a stage that
  runs on the build machine's platform. The final stage only copies files and sets their owner with
  `COPY --chown`. So the arm64 images built on an amd64 laptop with no emulation: all eight, for
  both platforms, in 112 s. Starting the arm64 images needs an arm64 machine, which is #123's CI
  runner.
- **`SERVER_ADDRESS=0.0.0.0` is set in the image**, because every app defaults to 127.0.0.1, which
  inside a container is unreachable. Management ports keep their 127.0.0.1 default until the chart
  opens them.
- **Probe paths differ per app**, which the chart's values must carry:

  | App | Management port | Liveness and readiness |
  | --- | --- | --- |
  | auth-service, account-service, transfer-service, onboarding-service | the app's own port | `/actuator/health/{liveness,readiness}` |
  | api-gateway | 8180 | `/actuator/health/{liveness,readiness}` |
  | notification-service | 8184 | `/admin/health/{liveness,readiness}` |
  | momo-simulator, ghipss-simulator | 8185, 8186 | `/admin/health/{liveness,readiness}` |

  Boot enables the probe groups when it detects Kubernetes; outside it, set
  `MANAGEMENT_ENDPOINT_HEALTH_PROBES_ENABLED=true`.
- **Mounted files must be readable by the container's user or group 0.** The first run failed
  because auth-service's signing key, mode 600 and owned by the laptop's user, couldn't be read by
  UID 10001. auth-service now says so instead of "not found". On Kubernetes a Secret volume's
  `defaultMode` and the pod's `fsGroup` handle it. Locally, `load/run.sh` runs the containers as
  the laptop's UID in group 0, which also shows that the image works under an arbitrary UID, as on
  OpenShift.
- **Memory:** heap at 50% of the limit, `MALLOC_ARENA_MAX=2`, and transfer-service at 768 MB, all
  measured under load (ADR 006's #121 amendment; `docs/metrics.md`).
- **The integration tests keep running jars in `eclipse-temurin:21-jre`, not the images.** The
  images are built from the jars that `verify` produces. Having the tests use them would mean a
  Docker build inside the Maven reactor, in both CI test jobs, to test the same JRE with the same
  jar. #123's image job starts each image and checks its readiness before pushing, which covers
  what the image adds: its layers, user and environment.
- **Buildpacks was measured, not adopted.** Its image is smaller (307 MB against 360 MB, from a
  base with no shell). But its memory calculator refuses 512 MB outright, and tuned to fit it
  leaves an 86 MB heap. Its cold build is 385 s for one app.

## Images in CI (#123)

| Job (check name) | Runs on | Does | Fails when |
| --- | --- | --- | --- |
| `Image scan` | PRs and `main` | Packages the jars, builds the eight images, then `security-scan.sh images` (pinned Trivy, `.trivyignore.yaml`) | HIGH or CRITICAL with a fix in any image |
| `Image smoke (amd64)`, `Image smoke (arm64)` | PRs and `main`, on `ubuntu-latest` and `ubuntu-24.04-arm` | `smoke-images.sh`: every image beside Postgres, Redis and Kafka, with its memory limit and 2 CPUs | An image that does not report ready and live within 3 minutes |
| `Publish images` | `main` only, after every other job | amd64 + arm64 to `ghcr.io/mawusikpodo/paylink-<app>:<commit>`, with an SBOM and build provenance; digests in the run's summary | A build or push error |

The release workflow (`release.yml`) does not build images. Its `Images` job checks that CI
published the tagged commit's images, then adds the version as a tag. A release therefore ships
the bytes CI tested on `main`.

### Decided while building (#123)

- **Scanned once, for amd64.** Both platforms' images come from the same Ubuntu release, with the
  same package versions and the same jars, so a second scan would repeat the first. Trivy's own
  binary is fetched per platform (`Linux-64bit` or `Linux-ARM64`), so the script also runs on an
  Arm laptop.
- **The smoke test runs on a real arm64 runner**, free for public repositories, not under QEMU.
  It is the first run of the arm64 images anywhere, and it is the k3s node's platform.
- **Throwaway secrets in CI.** The smoke job runs `dev-secrets.sh`, as a developer does once. The
  values exist only for that run. auth-service runs as the runner's UID in group 0, to read the
  mode-700 key; the other seven run as the image's UID 10001. So both cases are checked on every PR.
- **Each image job packages the jars itself**, as the dependency scan does (#82). That takes about
  two minutes, alongside the test jobs and off the critical path. Passing 500 MB of jars between
  jobs would be slower (#85).
- **The first image scan failed, on the base image.** Every image carried CVE-2026-136270, HIGH,
  in glibc 2.39-0ubuntu8.12 from `eclipse-temurin:21-jre-noble`. Ubuntu had published 8.13, but
  Adoptium's newest image, built 2 December, did not have it yet. The jars were clean.
  - The image now applies Ubuntu's updates in its own stage (`apt-get upgrade`), rather than
    accepting the finding until Adoptium rebuilds. A fix that exists ships the same day.
  - The cost is about 60 MB per image (account-service 360 to 420 MB): upgraded packages form a new
    layer over the old ones, but the layer is shared by all eight images.
  - That `RUN` executes on the target platform, so building arm64 on amd64 now needs QEMU. That
    affects the publish job and local multi-arch builds. The smoke jobs build natively on each
    platform.
  - It also means two builds of the same commit on different days can differ, whenever Ubuntu has
    published an update in between. #129's "redeploy only what changed" must compare the app's own
    layers, or accept that an Ubuntu fix rolls every app, which is arguably what it should do.
- **Nothing is pushed from a PR.** `Publish images` is the only job with `packages: write`, and it
  runs only for a push to `main`, after every check.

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

### Decided while building (#125)

- **k3d, not kind, locally.** k3d runs k3s itself in Docker, so the laptop gets the node's
  Kubernetes version, Traefik, local-path volumes and kube-router's NetworkPolicies.
  `deploy/scripts/k3d-up.sh` builds it all in about 4 minutes. It runs at a smaller size
  (`environments/k3d/`, about 5 GB in all) to fit beside a desktop.
- **Files:**
  - `deploy/helm/paylink-app` is the one chart for the apps;
  - `deploy/helm/values/<app>.yaml` holds what an app is;
  - `deploy/helm/environments/<env>/` holds where it runs: `common.yaml` for every app, `<app>.yaml`
    for one;
  - installs combine the three, in that order.
- **Secrets are referenced, never templated.** Each app names only the keys it needs, as
  `secretEnv: {VAR: {secret, key}}`. The Secrets come from `deploy/.env` locally (`k3d-up.sh`), and
  from Sealed Secrets on k3s (#128), under the same names.
- **The issuer is the URL the client sees.** Services set `jwk-set-uri` beside `issuer-uri`, so they
  fetch keys in-cluster and only compare the issuer's name.
  - In #125 the local issuer was `http://localhost:9000` (a NodePort). Since #127 it is the
    public login name on both clusters: `https://login.127.0.0.1.sslip.io` locally,
    `https://login.<domain>` on k3s.
- **`enableServiceLinks: false`** on every pod. Otherwise the Service `kafka` puts
  `KAFKA_PORT=tcp://10.43…` into every pod's environment, which is exactly the variable Spring reads
  for the port. The same goes for `REDIS_PORT` and `POSTGRES_PORT`.
- **NetworkPolicies deny by default, and they work.** The namespace has a deny-all policy, and each
  chart allows its own callers. Probes from pods labelled as one app or another:
  - api-gateway to account-service is open;
  - momo-simulator to account-service is blocked;
  - api-gateway to Postgres is blocked;
  - an unlabelled pod to transfer-service is blocked.

  kube-router sees a NodePort connection's original source, which locally is k3d's load balancer on
  a Docker network. So `k3d-up.sh` allows that network into the three apps with a node port, and
  nowhere else. The kubelet's probes come from `10.42.0.1`.
- **The restricted Pod Security Standard is enforced** on the namespace. Every pod passes it:
  non-root, all capabilities dropped, RuntimeDefault seccomp. Every pod also has a read-only root
  filesystem except Kafka: the official image writes its configuration into `/opt/kafka/config` at
  start. The restricted standard does not require a read-only root, so Kafka still passes.
- **The data stores are in this story, without backups.** The full stack needs them; #126 adds
  backups and the restore drill.
  - `paylink-data/files/init-databases.sql` is a copy of compose's, because a chart can't read
    outside its folder. CI fails if they differ.
- **No dropped requests during a deploy, measured** (`load/rollout.sh`, `docs/metrics.md`).
  - Rolling api-gateway, account-service and transfer-service under steady traffic dropped none of
    10,570 requests.
  - Without the 10 s `preStop` pause it dropped 40 of 7,798. The gateway's old pod closed
    connections the Service still sent it (23 `EOF`), and the gateway kept routing to
    account-service's old pod (17 `503`).
  - `maxUnavailable: 0` and readiness probes alone are not enough: endpoints take a moment to
    update, and the pause covers that moment.
- **What only the node can show:** ADR 006's full-size limits, the HPA, Traefik routes (#127) and
  GHCR images. `helm-check.sh` renders the k3s environment in CI, but installing it waits for
  the Oracle node (#124).

### Decided while building (#126)

- **The data stores were already on volumes (#125).** #126 adds the backup and the restore.
- **`pg_dump` per database, nightly, from a CronJob in the data chart.** Each dump runs inside a
  transaction that exports its snapshot. `pg_dump --snapshot` reads that snapshot, and the same
  transaction records a fingerprint: exact row counts per table and, for `account_db`, a hash of
  every balance. A restore recomputes the fingerprint and must match exactly.
  - Proven under load: a backup taken while 40 customers sent transfers (and while three services
    rolled) restored with a matching fingerprint.
- **The books are checked after a restore, not just the rows:**
  - every balance equals its credits minus its debits;
  - every balance equals its last entry's `balance_after`;
  - all balances sum to zero.

  These are the same rules account-service's nightly reconciliation checks. The live data passes
  them; so does every restore.
- **Encrypted before upload, with rclone's crypt.** The provider stores ciphertext; each block is
  authenticated, so a changed byte fails the restore ("failed to authenticate decrypted block").
  That was tested by altering a stored dump. File names stay readable (dates and database names).
  - The passphrase is the weak point: it lives in the cluster the backups must outlive, so the
    runbook makes keeping a copy outside a step.
- **rclone for the S3 side.** One small, official image speaks Oracle's S3-compatible API, encrypts,
  verifies uploads (`cryptcheck`) and deletes by age. Locally, `rclone serve s3` is the bucket, so
  the whole path is tested on k3d with no cloud account, and with no second product to run.
- **Retention in the job, not a bucket lifecycle rule:** `rclone delete --min-age 14d` after each
  upload. It works the same on any S3, and was tested by backdating a backup 15 days.
- **The backup's Oracle user can only write objects in its one bucket.** So the job never creates
  the bucket: it is made once in the console, and rclone is told not to check for it.
- **The restore is a script that starts a Job** (`deploy/scripts/restore.sh`) with the backup's
  scripts and network label.
  - It drills into `<db>_restore` beside the live data by default.
  - `--replace` needs the owning app scaled to 0 and the database name typed back.
- **Found while measuring:** `ledger_entry` has no index on `account_id`, which
  `LedgerEntryRepository.findByAccountId` (paged history) uses. At 2 million entries, a query by
  account scans the table. The ledger checks avoid it with one sorted pass. The index itself is
  account-service's change, not this story's.
- **A new pod's first connections can be refused** for a second or two, until kube-router has
  added the pod to the NetworkPolicy. A short-lived Job meets this every time, so the scripts wait
  for Postgres first.

### Decided while building (#127)

- **Two names, one per public app:** `api.<domain>` (the gateway) and `login.<domain>` (auth-service).
  The login is a separate origin from the API, which keeps the session cookie and the login form off
  the API's name. Each environment sets `domain` once; hosts and the issuer derive from it.
- **The login's routes are an allowlist of exact paths:** the form, the OAuth 2.0 and OpenID
  Connect endpoints, logout, and `/.well-known/` as a prefix. `/internal` (user management),
  `/actuator` and `/v3/api-docs` share the port and get no route.
  - Traefik matches `pathType: Prefix` as a plain string, so `/login` also routed `/loginx`.
    Hence `Exact`. Found by probing, before any route went public.
- **The HTTPS redirect is per route** (a Traefik middleware on each Ingress), not on the whole
  port-80 entrypoint. cert-manager's HTTP-01 challenge routes must answer on plain HTTP.
- **HTTP-01, not DNS-01:** it needs no DNS provider's API key in the cluster, and the node already
  has port 80 open (#124). The cost is no wildcard certificate, which two names don't need.
- **The k3d cluster gets certificates the same way as the node.** Pebble, Let's Encrypt's test
  CA, runs in the cluster, so cert-manager, the challenge pods under the `restricted` policy, the
  NetworkPolicy that lets Traefik reach them, and the redirect leaving challenges alone are all
  tested before the node exists. A self-signed issuer would have tested none of that.
  - sslip.io names resolve to 127.0.0.1, so the laptop reaches Traefik on 443. Inside the
    cluster 127.0.0.1 is the pod itself, so a CoreDNS rewrite (local only) sends those names to
    Traefik. Without it, cert-manager's own check of the challenge URL was refused.
  - Pebble's certificates last 15 minutes, so local renewal happens every 10 minutes and is
    seen working. Pebble forgets everything when it restarts; `k3d-up.sh edge` detects that and
    starts a new ACME account.
- **On the node: a free name on the Public Suffix List** (DuckDNS, deSEC) or a domain of our own.
  Not sslip.io: it isn't on the list, so every user shares one weekly Let's Encrypt limit.
  Staging first, then production.
- **auth-service sees HTTPS behind Traefik without any setting.** On Kubernetes, Spring Boot trusts
  `X-Forwarded-*` from private addresses, so its redirects say `https://`. Traefik replaces those
  headers on requests from outside, so a client can't forge them.
- **Found while testing:** after a pod becomes ready, Traefik keeps sending some requests to the
  old one for about 1.5 s. The preStop pause (#125) covers that: rolling the gateway through Traefik
  dropped 0 of 2,640 requests. But the login form's session lives in one pod's memory. A login in
  progress during an auth-service rollout fails and has to be retried. The regression suite now
  waits for the old pod to go. Sessions in Redis would fix it for users; that is a separate story.

### Decided while building (#128)

- **Sealed Secrets, as ADR 006 chose.** The controller (chart 2.22.0, controller 0.41.2) runs in
  kube-system. `kubeseal` is pinned in `k8s-tools.sh`.
- **One script owns every secret** (`deploy/scripts/sealed-secrets.sh`): install, cert, generate,
  import, apply, rotate, backup-key. Values are random, made on the laptop in a private temporary
  directory, sealed and shredded. Only two are ever shown, once: the ADMIN's password and the
  backups' keys, which a person must keep.
- **Sealing is offline, against `cert.pem` in Git.** `apply` and `rotate` first check the cluster's
  certificate matches it, so one cluster's secrets never reach another. That check stopped `apply`
  when the key was lost in testing.
- **Key renewal is off** (`keyrenewperiod=0`). The controller's 30-day renewal adds a key and keeps
  the old ones, so nothing old stops working and each new key needs a new backup. Real rotation is
  re-sealing the values, which `rotate` does per secret.
- **Not everything rotates the same way.**
  - The database password also changes in Postgres (`ALTER USER`, password on stdin).
  - The backups' passphrase never rotates in place: existing backups would become unreadable.
  - The ADMIN is replaced, not rotated: auth-service only creates one that doesn't exist.
- **Restarts after a rotation went one Deployment at a time.** All seven at once passed Postgres's
  100 connections: at rest the seven pools hold 70, and a rolling pod briefly holds two pools.
  Superseded by #149, which sized the pools so all of them can restart together.
- **The local cluster keeps `deploy/.env`'s values**, so it can be recreated in minutes.
  `SECRETS=sealed` rehearses the k3s path on a fresh cluster. The regression suite then uses the
  cluster's own ADMIN and client secrets.
- **Found while testing gitleaks against sealed files:** an allowance with `paths` exempts the whole
  file, whatever its `condition` says. The two existing allowances had made every secret under
  `docs/portal/` and `/src/test/` invisible. All three are now patterns only (`docs/security.md`).

### Decided while building (#149)

- **Pools sized from measurement, not guessed.** Busy connections per database were sampled every
  200 ms (`load/connections.sh`) during the p3 load on images (23,699 transfers) and on k3d.
  - transfer-service filled its pool of 10 in every run. account-service reached 7 steady and 8
    while everything restarted. Both keep 10.
  - auth-service and the simulators never used more than 2, so 4. onboarding-service and
    notification-service never more than 1, so 3.
  - Every pool keeps 2 idle (`minIdle`), not all 10, so a quiet cluster holds about 21 connections,
    not 70.
- **The budget is a check, not a comment.** `helm-check.sh` reads the rendered manifests: every app
  using `paylink-db` must set `dbPool`. Each needs pool × (most pods + 1): the HPA's maximum, plus
  the extra pod of a rollout. The total plus a reserve of 10 (backup, restore drill, psql) must fit
  `max_connections`. CI fails otherwise. Today: k3d 86 and k3s 96 of 120.
- **Postgres to 120 connections, set explicitly** (`postgres.maxConnections`). An idle connection
  costs about 3 MB (measured); 120 at work, each sorting in `work_mem`, is about 600 MB with
  `shared_buffers`. That's inside the 1 GiB ADR 006 gives Postgres, so its figure stands.
- **Shown by restarting every app at once under load.** Before, Postgres refused 91 connections, two
  services crash-looped on start-up and one request was dropped. After, nothing was refused,
  restarted or dropped, and connections peaked at 68 of 120.
  - One rerun is discarded: the laptop was frozen for 54 minutes mid-run (its slowest request
    "took" 54 minutes), and 13 reads failed right after it woke. The rerun was clean.
- **Sizes are per app in `values/`, not in `application.yml`:** what fits depends on how many pods
  each environment runs. Locally the jars keep Hikari's default of 10.

### Decided while building (#129)

- **One revision: `deploy/k3s` carries `main` and the tags.** Argo CD 3.6 refuses an Application
  whose sources read one repository at two revisions ("cannot reference a different revision of
  the same repository"), so the planned chart-from-`main`, tags-from-`deploy/k3s` split fails. CI
  now merges each commit of `main` into `deploy/k3s` (it cannot conflict: only the branch has the
  tag file), then commits the tags on their own. ADR 006 decision 10 is amended.
  - Rejected: a second repository for the tags. It works, but needs a token that can write to
    another repository, kept as a secret. The workflow's own token is enough here.
- **Only what changed rolls, by content, not by digest.** Each app's key is the sha256 of its jar and
  the Dockerfile. With `project.build.outputTimestamp` fixed in the parent POM, two builds of the
  same sources gave byte-identical jars. The image digest would not do: the image's `apt-get
  upgrade` step and the SBOM and provenance attestations can change it between builds of the same
  sources. A merge that changes no app still merges into `deploy/k3s`, so a chart change deploys.
- **A late job can't deploy old code.** The tag file records the newest commit deployed. A run whose
  commit is an ancestor of it changes nothing. One deploy job runs at a time (`concurrency`); the
  script also retries a refused push.
- **Rollback is a command, not `git revert`** (decision 12 amended). Reverting an older tag commit
  conflicts once a later deploy has rewritten the file. And a revert would be undone by the next
  merge, which sees an unchanged app and a different key. `deploy-images.sh rollback <app>` puts the
  previous tag back and keeps the bad build's key, so later merges leave the app alone until its
  content changes. It runs as the "Roll back" workflow, so only the workflows' deploy key pushes to `deploy/*`.
- **One root Application, the rest from Git.** `argocd.sh install` applies `paylink`, which
  renders `deploy/argocd/apps`: an Application per app, plus the data stores, the edge and the
  sealed secrets. The data stores and secrets have no deletion finalizer, and the secrets are never
  pruned: removing an Application or a file must not delete a database or a key.
- **Argo CD without Dex, notifications or the ApplicationSet controller,** reached by
  `kubectl port-forward` only. In use on k3d: 343 MiB, against 960 MiB of limits (ADR 006 gives
  1 GB).
- **Rehearsed on k3d against the published images** (`deploy/argocd/k3d-rehearsal.yaml`): k3d's
  values, k3s's tags, images pulled from GHCR. A failing deploy took no traffic: its pod crash-looped,
  the Service kept only the old pod, and 15,961 requests over 6 minutes saw none dropped.
- **Polling, not a webhook.** Argo CD checks Git every 60 s plus up to 30 s of jitter. A webhook
  would need Argo CD reachable from GitHub, which #127 deliberately avoided.

### Decided while building (#145)

- **The history index comes now, not in Phase 7.** #126 showed that a wallet's history read all
  2 million ledger entries. Phase 7 still does keyset paging and measures it; it starts from these
  numbers instead of from a full scan.
- **`(account_id, created_at DESC, id DESC)`:** the page's filter and its exact order, so Postgres
  reads the first 20 entries and stops. The count query reads only the index (index-only scan).
- **Built `CONCURRENTLY`.** On k3d's 2 million entries a plain build took 0.98 s and held up every
  posting for as long; the slowest test write waited 983 ms. A concurrent build took 1.54 s, and
  the slowest write took 125 ms (median 84 ms). The cost is a slower build and no transaction.
  Both builds were measured with the same rolled-back inserts running every 100 ms.
- **Flyway's lock is session-level in account-service** (`spring.flyway.postgresql.transactional-lock:
  false`). With the default, Flyway holds its lock in an open transaction. `CREATE INDEX
  CONCURRENTLY` waits for every older transaction, so the migration waited on Flyway, forever.
  The integration tests found it.
- **V5 drops any leftover index first.** A concurrent build that fails leaves an invalid index of
  the same name; dropping it makes V5 safe to run again (`docs/runbooks/migrations.md`).
- **Still slow: the busiest account's count.** The FUNDING account has a million entries, and the
  count reads a million index entries: 39 ms, from 53 ms. No customer has that history, and
  keyset paging (Phase 7) does without the count.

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
