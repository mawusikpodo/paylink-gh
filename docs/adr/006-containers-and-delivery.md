# ADR 006: Containers, hosting and delivery

- **Status:** Accepted
- **Date:** 2026-12-15
- **Design note:** [phase5-delivery.md](../design/phase5-delivery.md)
- **Story:** #120

## Context

After Phase 4, PayLink runs only from jars: `regression/run.sh` and `load/run.sh` start them on the
laptop, and the integration tests copy them into `eclipse-temurin:21-jre` containers. Postgres 16,
Redis 7.4 and Kafka 4.3 come from `deploy/docker-compose.yml`. There are eight Spring Boot
applications to ship: six services (api-gateway 8080, auth-service 9000, account-service 8081,
transfer-service 8082, onboarding-service 8083, notification-service 8084) and two rail simulators
(momo 8085, ghipss 8086). Kong runs locally under a compose profile, only to compare it with the
Spring Cloud gateway (#33).

Phase 5's gate: **a merged PR reaches a k3s cluster with no manual step; one rollback and one
database restore are practised; the core services also run on OpenShift.**

Three facts have changed since the plan was written, and they shape this decision:

- **Oracle's Always Free Arm allowance is now 2 OCPUs and 12 GB in total** (1,500 OCPU hours and
  9,000 GB hours a month for `VM.Standard.A1.Flex`), not the 4 OCPUs and 24 GB the plan assumed.
  Block storage is 200 GB including boot volumes; Object Storage is 20 GB.
  ([Oracle: Always Free resources](https://docs.oracle.com/en-us/iaas/Content/FreeTier/resourceref.htm),
  read 2026-12-15.)
- **Bitnami's free images are gone.** Since August 2025 the versioned images sit in an unpatched
  `bitnamilegacy` archive, and the free hardened set has only `:latest` tags, meant for
  development. The charts still default to images that no longer update.
  ([Broadcom](https://community.broadcom.com/blogs/beltran-rueda-borrego/2025/08/18/how-to-prepare-for-the-bitnami-changes-coming-soon),
  [CNCF](https://www.cncf.io/blog/2025/09/24/cncfs-helm-project-remains-fully-open-source-and-unaffected-by-recent-vendor-deprecations/).)
- **The community ingress-nginx controller was retired in March 2026**: no further releases or
  security fixes. ([Kubernetes blog](https://kubernetes.io/blog/2025/11/11/ingress-nginx-retirement/),
  [follow-up statement](https://kubernetes.io/blog/2026/01/29/ingress-nginx-statement/).)

## Decision

1. **One Dockerfile for all eight applications** (`deploy/docker/Dockerfile`, `ARG APP`). It packages
   the jar Maven already built and tested, and does not run Maven inside Docker. Two stages:
   - the first, on the build platform, splits the Boot jar into layers
     (`java -Djarmode=tools extract --layers --launcher`);
   - the second copies the layers in, dependencies first, so a code-only change rebuilds one small
     layer.

   Buildpacks (`spring-boot:build-image`) is measured for comparison in #121, but not used. Its
   images are smaller: 307 MB against 360 MB, from a base with no shell. Its memory calculator
   refuses to start in 512 MB, and once tuned to fit it leaves an 86 MB heap. It takes minutes per
   app where the Dockerfile takes seconds. And it hides the decisions this phase is meant to show.
2. **Base image: `eclipse-temurin:21-jre-noble`, pinned by digest.** It is the image the integration
   tests already run, it is multi-arch (amd64 and arm64), and Ubuntu's security fixes land quickly,
   which matters under a gate that fails on HIGH and CRITICAL with a fix. Distroless is smaller but
   has no shell, which compose health checks and `kubectl exec` debugging need. Alpine's musl JDK
   builds are a second, less tested target.
3. **Images run as UID 10001 with files owned by group 0 and group-writable.** Kubernetes runs them as
   that non-root user. OpenShift substitutes a random UID in group 0 and needs no custom SCC. The JVM
   gets `-XX:MaxRAMPercentage=50 -XX:+ExitOnOutOfMemoryError` (was 75; amended by #121, below), so the heap follows the container
   limit and an out-of-memory JVM restarts.
4. **Images are built in CI, multi-arch, scanned, then pushed to GHCR.** `docker buildx` builds
   `linux/amd64,linux/arm64`. Only the final stage runs under QEMU, and it only copies files, so
   emulation costs seconds. `trivy image` gates each image with ADR 005's rule: fail on HIGH or
   CRITICAL with a fix, same pinned binary, same `.trivyignore.yaml`. PRs build and scan; pushes to
   `main` also push `ghcr.io/mawusikpodo/paylink-<app>:<git sha>`, and `v*` tags add the version.
   Each image has an SBOM and OCI labels. Packages are public, like the repository, so the cluster
   needs no pull secret.
5. **Hosting: one k3s node on one Always Free Arm VM (2 OCPUs, 12 GB), Ubuntu LTS.** Splitting 2 OCPUs
   into a server and an agent would leave each with one core and 6 GB, too little for the control
   plane and four JVMs. The plan's second node is dropped while the allowance stays this size. The
   fallback, if Oracle signup or capacity fails, is an x86 VPS with at least 16 GB: the charts, images
   and Argo CD setup move unchanged, because the images are multi-arch. `kind` stays the local
   cluster.
6. **One Helm chart, used once per application.** `deploy/helm/paylink-app` templates a Deployment,
   Service, ConfigMap, HPA, probes, resources, NetworkPolicy and security context. Each application
   has a values file under `deploy/helm/values/`. Each is its own Argo CD Application, so it syncs and
   rolls back alone. A second chart, `deploy/helm/paylink-data`, holds the data stores. An umbrella
   chart would make every rollback a rollback of everything; a chart per application would repeat the
   same templates eight times.
7. **Data stores: plain StatefulSets on the same official images as compose** (`postgres:16-alpine`,
   `redis:7.4-alpine`, `apache/kafka:4.3.2` in KRaft), one replica each, on k3s's local-path volumes.
   This is the smallest setup that fits 12 GB, and it runs the exact images the tests use.
   - Backups: a nightly CronJob runs `pg_dump` per database to Oracle Object Storage through its
     S3-compatible API, keeping 14 days. Twenty GB is ample.
   - A single replica means no failover. That is accepted for a demo and said plainly in
     `docs/deploy.md`.
8. **Ingress: k3s's bundled Traefik, with cert-manager and Let's Encrypt.** Only api-gateway and the
   auth-service login are exposed. Kong stays a local comparison and is not deployed. ingress-nginx is
   retired. Gateway API is the direction of travel, but the plain Ingress API is enough for two
   hostnames, and OpenShift uses Routes instead.
9. **Secrets: Sealed Secrets.** The controller is about 50 MB, and the encrypted secrets live in
   Git next to the charts. Vault needs its own storage, unsealing and a few hundred MB. The
   controller's private key is backed up outside the cluster, or every sealed secret is lost with
   the node.
10. **Delivery: Argo CD watches a deploy branch that carries `main` and the image versions**
    (amended by #129).
    - After the images are pushed, a CI job merges the commit into `deploy/k3s`, then commits the new
      tags in `environments/k3s/images.yaml`. The commit message names the source commit and PR.
    - Each Argo CD Application reads its chart, values and tags from `deploy/k3s`, one revision.
      Sync is automated, with self-heal and prune.
    - *Amended by #129.* The plan was two sources per Application: the chart and values from
      `main`, the tag file from `deploy/k3s`. Argo CD refuses that: "cannot reference a different
      revision of the same repository". The way round it would be a second repository and a token
      to write to it. Merging `main` into the branch keeps one repository and the workflow's own
      token, and a chart change still reaches the cluster only through a reviewed PR on `main`.
    - The workflow commits to a separate branch because `main` only takes reviewed PRs. A ruleset on
      `deploy/*` lets only a deploy key push to it, and only the workflows hold that key (GitHub
      doesn't offer the Actions app as a bypass on a personal repository).
    - Argo CD Image Updater is not used: it is one more controller in 12 GB, and the job that built
      the image already knows its tag.
11. **Only what changed is redeployed.** Builds are reproducible: `project.build.outputTimestamp` in
    the parent POM and `SOURCE_DATE_EPOCH` for buildx. An unchanged application therefore gives the
    same image digest, and the workflow bumps only the images whose digest changed. On a 2-OCPU node,
    restarting eight JVMs on every merge would cost minutes of CPU for nothing.
12. **Rollback is a commit on `deploy/k3s`.** `argocd app rollback` refuses to run while automated
    sync is on, so the GitOps rollback is the honest one. The "Roll back" workflow puts an app's
    previous tag back, and Argo CD rolls the previous image in. A bad chart change is a revert PR on
    `main`. Both are written up in `docs/deploy.md` and practised in #133.
    - *Amended by #129.* The plan was `git revert` of the tag commit. Every deploy rewrites the tag
      file, so reverting any but the newest conflicts. And the next merge would put the bad image
      back, because its content had not changed. The rollback keeps the bad build's content key, so
      CI leaves the app on the old image until its content changes: the fix, or a revert on `main`.
13. **Resource budget for 12 GB** (limits; requests a little lower):

    | Component | Memory |
    | --- | --- |
    | k3s, Traefik, metrics-server, CoreDNS | 1.2 GB |
    | Argo CD (no Dex or notifications) | 1.0 GB |
    | cert-manager, Sealed Secrets | 0.3 GB |
    | Postgres (6 databases) | 1.0 GB |
    | Kafka (512 MB heap) | 1.0 GB |
    | Redis | 0.2 GB |
    | 5 services at 512 MB, transfer-service at 768 MB (amended by #121) | 3.3 GB |
    | 2 simulators at 384 MB | 0.75 GB |
    | **Total** | **8.7 GB** |
    | Headroom: OS, a surge pod, an HPA replica | 3.3 GB |

    CPU is the tighter limit: eight Spring Boot apps starting together on 2 OCPUs take minutes. Each
    Deployment therefore has a startup probe with room for a slow start. Rollouts use
    `maxSurge: 1, maxUnavailable: 0`, and only changed apps roll. The HPA is kept at one to two
    replicas, for api-gateway and transfer-service only. If the budget does not hold, the simulators
    drop to 256 MB first, then Kafka to a 384 MB heap.
14. **The cluster is locked down from the first deploy:**
    - the namespace enforces the `restricted` Pod Security Standard (non-root, read-only root
      filesystem with an `emptyDir` for `/tmp`, all capabilities dropped);
    - NetworkPolicies deny by default;
    - a read-only RBAC kubeconfig is kept for support use.

    onboarding-service's documents need a volume, `ONBOARDING_DOCUMENTS_DIR` on a persistent volume
    claim; every other service is stateless.

## Alternatives considered

- **Bitnami charts for Postgres, Redis and Kafka** (the plan's choice). Their images no longer get
  security fixes for free, so they would fail the image gate within weeks, or need a paid
  subscription.
- **Operators: CloudNativePG for Postgres, Strimzi for Kafka.** They are the production answer:
  failover, point-in-time recovery, managed upgrades. Here each needs its own controller, and
  Strimzi's alone runs to hundreds of MB, with one replica to manage. Revisit CloudNativePG if
  the cluster grows past one node. It is the first change a bank would ask for.
- **A Maven build inside the Dockerfile** (the plan's "multi-stage with Maven"). It builds the jars a
  second time without CI's Maven cache, and under QEMU for arm64, which turns minutes into tens of
  minutes. The jars CI tested are the ones that ship.
- **Two Arm VMs of 1 OCPU and 6 GB.** That gives a real server and agent split, but neither node
  can hold the control plane and the JVMs comfortably.
- **A paid Oracle account,** which, by some reports, keeps the old 4 OCPU and 24 GB allowance. This
  is not confirmed by Oracle. It risks charges and is not needed for the gate.
- **ingress-nginx.** Retired; no security fixes after March 2026.
- **Argo CD Image Updater with Git write-back.** It works, but it is another controller to run and
  upgrade, and it has known issues with multi-source Helm applications.
- **CI committing tags straight to `main`.** That needs a bypass of branch protection, which the
  Phase 4 retro asked to close ("enforce for admins").
- **HashiCorp Vault.** It brings dynamic secrets and audit logging, but needs storage, unsealing and
  memory the node lacks. Sealed Secrets covers "no plain secrets in Git".
- **Flux instead of Argo CD.** It is lighter, but Argo CD's UI shows the sync and rollback history the
  gate asks for. Argo CD is also what OpenShift GitOps ships, so it carries over.

## Consequences

- A merge to `main` deploys by itself. A deploy is a commit on `deploy/k3s`, so
  `git log --first-parent` there is the release history and the rollback list. Releases per week and rollbacks are counted from it.
- One node and one replica of each data store means a node failure is an outage. Nightly backups
  bound the data loss to a day, and the restore is practised (#126). The read-me says so.
- #124's acceptance criteria change from two VMs to one, and #127 routes to api-gateway, not Kong.
- Every image runs on amd64 and arm64, so the same tags run on Oracle, a VPS, `kind` and OpenShift.
- The image scan becomes the eighth required check on `main`.
- The integration tests can later run the built images instead of copying jars into
  `eclipse-temurin:21-jre`. #121 decides whether that is worth the build-order change.

## Amendment (#121, 2026-12-15): heap at half the limit, transfer-service at 768 MB

Measured under the Phase 3 baseline load, with each container capped at 2 CPUs (`docs/metrics.md`,
"Phase 5: container images under load"). A Spring Boot app here needs about 270 MB outside the
heap: metaspace and class space, code cache, symbols, and native allocations. At 75%, transfer-service
held 98% of 512 MB; lowering the heap to 65% changed its peak by 3 MB. Its heap ceiling plus what
lies outside the heap was more than 512 MB, so the kernel could have killed it with no Java error.

- The image sets `-XX:MaxRAMPercentage=50` and `MALLOC_ARENA_MAX=2`, which caps glibc's per-CPU
  allocation pools.
- transfer-service gets 768 MB; the other services stay at 512 MB and the simulators at 384 MB.
- At peak, every container then stays under 75% of its limit: transfer-service 62% of 768 MB,
  account-service 71% of 512 MB.
- Budget: 8.7 GB, leaving 3.3 GB of headroom.
- With 2 CPUs and under 1,792 MB, the JVM picks the Serial collector by itself. That is the right
  choice for heaps of this size; G1 would only add memory.
