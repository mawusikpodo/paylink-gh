# Metrics log

Record a "before" number before each improvement and an "after" number when it is done.
Keep the raw evidence (k6 reports, JaCoCo HTML, scan output, postmortems) in the repo or
attached to the GitHub Release, and link it here. Each row becomes one CV bullet.

| Metric | Phase | Before | After | Date | Evidence |
| --- | --- | --- | --- | --- | --- |
| Balance drift after 100 parallel transfers (GHS) / negative wallets | 1 | n/a (new system) | 0.00 / 0 | 2026-12-11 | `PostingServiceIT` (100 random transfers across 10 wallets; 100 between the same two wallets), `TransferServiceIT` (100 end to end through both services), CI |
| Services where one transfer's correlation ID appears in the logs | 2 | n/a (no gateway, no IDs) | 3 of 3 (gateway, transfer-service, account-service) | 2026-12-11 | `Phase2GateIT` (one transfer through the gateway, every service's JSON logs parsed), CI |
| Failed transfers under injected faults (%) | 3 | 0.0 (0 of 24,506 FAILED or REVERSED) | 0.0 (0 of 24,363) | 2026-12-14 | `load/results/p3off12140822`, `load/results/p3on12140854`; see below |
| Duplicate debits under retries | 3 | 618 (GHS 15,745.36 taken twice; 618 client retries) | 0 (606 client retries) | 2026-12-14 | same runs; ledger debits on the runs' wallets: 25,124 for 24,506 intents before, 24,363 for 24,363 after |
| Line / branch coverage (%), all modules | 4 | 91.59 / 78.77 (2,876 of 3,140 lines, 731 of 928 branches); not enforced | 94.48 / 83.54 (2,993 of 3,168 lines, 802 of 960 branches); a floor per module, required on `main` | 2026-12-14 | Before: `./mvnw clean verify` then `deploy/scripts/coverage.sh`; per module below. After: the Coverage gate's merged report on `main` at a6cb0cc ([run 49406653167](https://github.com/mawusikpodo/paylink-gh/actions/runs/49406653167)) |
| PR pipeline: required checks / push to last check | 4 | 4 checks ("Build and test", 6 min 56 s, the long pole; scans and CodeQL alongside), about 7 min | 7 checks, one per gate; 9 min 34 s (Lint 16 s → Unit 1 min 5 s → Integration 7 min 38 s → Coverage 23 s); a formatting slip fails in 16 s, a unit test in about 1.5 min | 2026-12-14 | Before: PR #105's run 49358355306. After: PR #106's run 49365716604 (#85); budget 15 min (ADR 005) |
| Bad PRs that could merge into `main` | 4 | Any: one "Build and test" job, no coverage floor, no scans | 0 of 3: a failing test blocked by Unit tests ([#109](https://github.com/mawusikpodo/paylink-gh/pull/109), [run](https://github.com/mawusikpodo/paylink-gh/actions/runs/49407167484/job/152072518936)); a coverage drop blocked by the Coverage gate ([#110](https://github.com/mawusikpodo/paylink-gh/pull/110), [run](https://github.com/mawusikpodo/paylink-gh/actions/runs/49407186378/job/152079105756)); a critical CVE blocked by the Dependency scan ([#111](https://github.com/mawusikpodo/paylink-gh/pull/111), [run](https://github.com/mawusikpodo/paylink-gh/actions/runs/49407209654/job/152072502532)) | 2026-12-14 | #88; each PR closed unmerged, details below |
| Escaped defects per release | 4 | n/a (no release, no label before Phase 4) | v0.4.0: 6, all fixed before the release (#90, #100 to #103, #108); found by new tests (4), a flaky run (1) and the regression workflow (1), none by a user | 2026-12-14 | `deploy/scripts/escaped-defects.sh v0.4.0`; the table in each Release's notes |
| High/critical vulnerabilities open | 4 | 3 high, 0 critical (6 findings in all: lz4-java and snappy-java via kafka-clients, in 2 services); 0 secrets in 47 commits | 0 high, 0 critical (0 findings of any severity); all 6 fixed the day they were found | 2026-12-14 | `docs/security.md` (Trivy 0.77.0 on the Boot jars, gitleaks 8.30.1 on history); CodeQL baseline (#83): 1 high (a false positive, dismissed with its reason), 2 medium (fixed). After: #84 pins lz4-java 1.11.4 and snappy-java 1.1.10.12, rescanned with `deploy/scripts/security-scan.sh` |
| Releases per week / rollbacks | 5 | | | | v0.4.0, the first, published 2026-12-15 by `release.yml`; Phase 5 measures the rate |
| Change failure rate (%) | 5 | | | | |
| Mean time to recovery (min) | 6 | | | | |
| History API p95 latency (ms) | 7 | | | | |
| Cache hit ratio (%) | 7 | | | | |
| Real users / weekly active users | 10 | | | | |
| Sprint items delivered on time (%) | All | | | | |

## Phase 4: coverage per module (#77)

Before: the clean build of 2026-12-14 (489 tests), with `*Application` classes excluded. The lowest
of that run and the three latest CI runs on `main` sets each floor: rounded down, less one point.
(The oldest CI run predates simulator-support's current code, so it counts for the other modules only.)
After (#78): clean build of 2026-12-14 for the two modules #78 raised; their floors moved to one point
under the new figures. The other modules are unchanged.

| Module | Lines % | Branches % | Line floor | Branch floor | After (#78) |
| --- | --- | --- | --- | --- | --- |
| ghipss-simulator | 100.00 | 96.43 | 99 | 95 | |
| momo-simulator | 99.02 | 93.75 | 98 | 92 | |
| api-gateway | 97.01 | 82.35 | 96 | 81 | |
| notification-service | 95.93 | 83.54 | 94 | 82 | |
| auth-service | 95.78 | 86.54 | 94 | 85 | |
| account-service | 94.32 | 75.86 | 93 | 74 | |
| onboarding-service | 91.71 | 82.67 | 90 | 81 | |
| transfer-service | 88.40 | 74.53 | 87 → 92 | 73 → 80 | 93.95 / 81.13 |
| common | 80.85 | 73.53 | 79 | 72 | |
| simulator-support | 74.68 | 63.64 | 73 → 99 | 62 → 92 | 100.00 / 93.18 |

## Phase 3: protections off and on (#59)

Two runs of [`load/run.sh`](../load/README.md) on one laptop, 2026-12-14: 50 virtual users for 10
minutes of wallet (40%), MoMo (35%) and bank (25%) transfers, seed 59, both rails at 15% `5xx`, 5%
timeouts, 2 s latency on 10% of calls and 5% duplicate MoMo callbacks. The client gives up on a request
after 3 s and sends it again with the same `Idempotency-Key`, up to 4 times. "Off" is
`PAYLINK_PROTECTIONS_ENABLED=false`: rail calls tried once, keys ignored. Breakers, bulkheads, time
limits, the dispatch job and reconciliation run in both.

| | Off | On |
| --- | --- | --- |
| Transfers intended | 24,506 | 24,363 |
| Requests (client retries) | 25,124 (618) | 24,969 (606) |
| Transfers created | 25,124 | 24,363 |
| Duplicate debits (intents debited twice) | 618 (589) | 0 (0) |
| FAILED or REVERSED | 0 | 0 |
| Still in flight 15 min after the load (all DEBITED or SENT, none lost) | 3,071 (12.5%) | 2,463 (10.1%) |
| Request duration p50 / p95 / p99 (ms) | 18 / 2,021 / 3,000 | 19 / 2,024 / 3,000 |

What it shows:

- **Every retry the server did not recognise became a second debit.** With keys ignored, each of the
  618 client retries made a new transfer: GHS 15,745.36 taken twice. With keys on, 606 retries made
  none; the ledger has exactly one debit per intended transfer.
- **No transfer failed in either run.** Rail failures leave a transfer DEBITED, and the dispatch job
  and reconciliation, which run with protections off too, send it again later. What rail retries buy
  is speed: fewer transfers waiting when the load ends (10.1% against 12.5%).
- **The backlog is throughput, not loss.** The dispatch job sends DEBITED transfers one at a time:
  about 100 a minute against a slow, faulty rail. The off run's 3,071 all settled in the 5 minutes
  before the on run, with faults off. The GhIPSS status job had the same problem and is fixed in #59 (it checked
  50 transfers every 15 s); sending DEBITED transfers in parallel is left for later.

#### After #73: the dispatch job in parallel

The same load with protections on (`load/run.sh on`, seed 59, same faults), after the dispatch job
started paging through every waiting transfer and sending them in parallel. Run `p3on12150104`, with
the change built from its branch.

| | Before #73 (`p3on12140854`) | After #73 (`p3on12150104`) |
| --- | --- | --- |
| Transfers intended | 24,363 | 24,526 |
| Duplicate debits | 0 | 0 |
| FAILED or REVERSED | 0 | 0 |
| Still in flight 15 min after the load | 2,463 (10.1%) | 0 |
| Time for every transfer to settle after the load | over 15 min | 6 min 19 s |

- **The backlog is gone.** Every one of the 24,526 transfers was COMPLETED 6 min 19 s after the load
  ended, with the rails still failing 15% of calls; none was flagged.
- **CV line:** "Made the rail retry job page and send in parallel within the rail's bulkhead: transfers
  still waiting 15 minutes after a 24k-transfer load under rail faults went from 2,463 to 0."
- **CV line:** "Under 15% rail failures and client retries, idempotency keys cut duplicate debits from
  618 (GHS 15.7k) to 0 across 24k transfers; no transfer failed or was lost."

## Phase 4 gate demo (#88)

Three throwaway PRs, each with one fault that passes Lint and compiles. Each was blocked by the
check named for it: GitHub showed the merge state as `BLOCKED`, and every other check passed (or,
after a failed Unit tests job, was skipped). All three were closed unmerged on 2026-12-14.

| PR | Fault | Blocked by | What the check said |
| --- | --- | --- | --- |
| [#109](https://github.com/mawusikpodo/paylink-gh/pull/109) | The name enquiry shows the holder's whole last name | Unit tests | `AccountHolderResponseTest`: expected "Ama M." but was "Ama Mensah". Integration tests and the Coverage gate were skipped |
| [#110](https://github.com/mawusikpodo/paylink-gh/pull/110) | `TransferFee` in transfer-service: 58 lines, 14 branches, no tests | Coverage gate | transfer-service branches 78.48% against an 80% floor. Lines held at 92.73% against 92%, so the branch floor did the catching |
| [#111](https://github.com/mawusikpodo/paylink-gh/pull/111) | `commons-text 1.9` in ghipss-simulator | Dependency scan | CVE-2022-42889 (Text4Shell), CRITICAL, fixed in 1.10.0: "ghipss-simulator has HIGH or CRITICAL findings with a fix" |

Vulnerabilities over the phase: 3 high and 0 critical at the baseline (#81), 0 of any severity after
#84, and still 0 on `main` at the end of the phase. The demo's critical one never reached `main`.


## Phase 5: container images under load (#121)

The Phase 3 baseline load (`load/run.sh on`: 50 users, 10 minutes, seed 59, 15% rail failures),
run with `STACK=images`. auth-service, account-service, transfer-service and both simulators ran
from their images with memory limits, and `docker stats` sampled every 10 seconds. Results:
`load/results/p3on12150904`, `p3on12150933`, `p3on12151004`, `p3on12151028`.

| Run | Heap share | CPUs per container | transfer-service peak (limit) | account-service peak (limit) | Transfers, all completed | p95 |
| --- | --- | --- | --- | --- | --- | --- |
| Jars, no limits (`p3on12150104`, Phase 3) | - | 12 | - | - | 24,526 | 2,038 ms |
| `p3on12150904` | 75% | 12 | 503 MiB (512, 98%) | 389 MiB (512, 76%) | 24,390 | 2,024 ms |
| `p3on12150933` | 65% | 12 | 500 MiB (512, 98%) | 398 MiB (512, 78%) | 23,939 | 2,030 ms |
| `p3on12151004` | 65% | 2 | 487 MiB (512, 95%) | 387 MiB (512, 76%) | 23,794 | 2,031 ms |
| `p3on12151028` (final) | 50%, `MALLOC_ARENA_MAX=2` | 2 | 480 MiB (768, 62%) | 362 MiB (512, 71%) | 24,119 | 2,025 ms |

Every run completed every transfer, with no flagged transfers, no duplicate debits and no
out-of-memory error. In each run the simulators peaked at 66 to 78% of 384 MiB and auth-service at
42 to 52% of 512 MiB.

- **The heap was not what filled the container.** Lowering the heap from 75% to 65% moved
  transfer-service's peak by 3 MiB. Its memory was all anonymous (cgroup `memory.stat`: 470 MiB
  `anon`, 2 MiB file cache).
- **Native Memory Tracking at exit, transfer-service** (5-minute run, 2 CPUs), in committed MiB:

  | Heap | Metaspace and class space | Code cache | Symbols | Shared classes | Other | Total |
  | --- | --- | --- | --- | --- | --- | --- |
  | 152 | 128 | 78 | 42 | 12 | 14 | 426 |

  The container showed 490 MiB, so about 60 MiB more was native malloc that NMT does not track.
  Roughly 270 MiB lives outside the heap. With a 333 MiB heap ceiling, transfer-service could
  outgrow 512 MiB and be killed by the kernel without a Java error.
- **Decision:** heap at 50% of the limit in the image, `MALLOC_ARENA_MAX=2`, and transfer-service
  at 768 MiB. ADR 006's budget, amended, still leaves 3.3 GB of headroom.
- **Images** (amd64, uncompressed): 332 to 385 MB with the Dockerfile; the application's own layers
  are 65 MB, and the rest is the JRE base.
  - All eight build in 21 s for this platform, and in 112 s for amd64 and arm64.
  - account-service starts in 4.2 to 4.5 s from either the Dockerfile or the Buildpacks image.
  - Buildpacks gives a 307 MB image, from a base with no shell, but takes 385 s for one app cold.
    Its memory calculator refuses 512 MiB outright, and once tuned to fit (50 threads) it leaves an
    86 MiB heap.
- **CV line:** "Sized JVM containers from Native Memory Tracking under load rather than defaults:
  found 270 MB of off-heap memory that would have had the kernel kill the transfer service at
  512 MB, and set limits that hold every service under 75% at peak across 24k transfers."

## Phase 5: images in CI (#123)

- **First image scan:** all eight images failed on one HIGH finding with a fix. It was
  CVE-2026-136270 in glibc 2.39-0ubuntu8.12 from the JRE base (`eclipse-temurin:21-jre-noble`, built
  2026-12-02); the jars were clean. Ubuntu's fix (8.13) was out, Adoptium's rebuild was not. Fixed
  the same day by applying Ubuntu's updates in the image, which costs about 60 MB per image
  (account-service 360 to 420 MB). Second scan: 0 HIGH or CRITICAL with a fix.
- **CI time:** 9.4 minutes from push to the last check (PR #139), against 9 min 34 s in Phase 4.
  The 15-minute budget holds. The image jobs run alongside the tests: Image scan 2 min 21 s, Image
  smoke 3 min 13 s on amd64 and 2 min 17 s on arm64.
- **arm64:** all eight images ready and live on a GitHub arm64 runner, the first run of them
  anywhere.
- **Gate demo:** throwaway PR [#140](https://github.com/mawusikpodo/paylink-gh/pull/140) removed the
  image's update step, shipping the JRE base as built. The required `Image scan` check failed on the
  glibc CVE in all eight images, the merge state was `BLOCKED`, and every other check passed. It was
  closed unmerged on 2026-12-15.
- **First publish:** `main` at `c207d7f` (CI run 49565103704) pushed all eight images to GHCR, each
  for linux/amd64 and linux/arm64 with SBOM and provenance attestations. The packages are public
  and pull anonymously, so the cluster needs no pull secret.
- **CV line:** "Added container image scanning and multi-arch smoke tests to CI without lengthening
  it (9.4 min); the first scan caught a HIGH glibc CVE in the vendor's JRE base image, fixed the
  same day by patching the image rather than accepting the risk."

## Phase 5: deploys without dropped requests (#125)

`load/rollout.sh` on the local k3d cluster: 40 customers through the gateway (a balance read each
second, a wallet transfer every 8th), no retries. api-gateway, account-service and transfer-service
were rolled one after another during the run. Results are in `load/results/ro*`.

| Run | Chart setting | Requests | Dropped | p95 | Max |
| --- | --- | --- | --- | --- | --- |
| ro1215174713 | as shipped: `maxUnavailable: 0`, readiness, 10 s `preStop` pause | 10,570 | **0** | 86 ms | 995 ms |
| ro1215175159 | control: the same without the `preStop` pause | 7,798 | **40** (0.5%) | 69 ms | 2,582 ms |
| ro1215175557 | as shipped, again | 10,440 | **0** | 76 ms | 2,887 ms |

- The control's drops: 23 closed connections (`EOF`) as api-gateway's old pod stopped while the
  Service still sent it traffic, and 17 `503`s while the gateway still routed to account-service's
  old pod. Rolling transfer-service dropped nothing even without the pause.
- Each rollout took 11 to 15 s on the laptop. The max latency is a request waiting for a new pod's
  first connections.
- The whole stack on k3d: up in 238 s from nothing. At idle it uses 2.5 GB in pods and 3.7 GB for
  the node. The regression suite passes against it: 83 requests, 73 assertions, 27 s including
  auth-service's restart.
- CV line: "Packaged eight Spring Boot services as Helm charts with zero-downtime rolling deploys:
  0 of 10,570 requests dropped across three deploys under load, against 40 dropped without the
  pre-stop drain."

## Phase 5: backups and a practised restore (#126)

On the local k3d cluster (`deploy/scripts/restore.sh`, `docs/runbooks/restore.md`). To time it at a
size that means something, `account_db` was given synthetic volume. That was 20,000 wallets, each
credited 50 times from the funding account, as balanced double-entry pairs: 2,006,720 ledger
entries, 391 MB.

| What | Result |
| --- | --- |
| Nightly backup job, 7 databases | 15 s; `account_db` dump 41.6 MB (3 s), the rest under 2 MB together |
| Restore drill of all 7 databases | **15 s** pod start to finish; `account_db` 6 s; total restore 9 s |
| Checks after restore | sha256 of every dump; fingerprints match (20,125 balances, row counts of 25 tables); ledger checks 3/3 |
| Backup taken during load (40 customers sending transfers, three services rolling) | restored with a matching fingerprint, ledger checks pass. The snapshot holds |
| One byte changed in a stored, encrypted dump | restore refused: "failed to authenticate decrypted block". Nothing changed |
| Retention | a backup backdated 15 days was deleted by the next run; 4 recent ones kept |
| What leaves the cluster | ciphertext only: no stored file begins with `pg_dump`'s `PGDMP` header |

- With real data only (125 accounts, 6,720 entries) the same drill took 10 s.
- The node's numbers will differ (2 OCPUs, real data); measure again there (#124).
- CV line: "Built encrypted nightly Postgres backups with a verified restore: every restore is
  checked against a fingerprint taken in pg_dump's own snapshot, and the ledger is proven
  balanced. 2 million ledger entries restored and verified in 15 seconds."

## Phase 5: public HTTPS (#127)

On the local k3d cluster, through Traefik with certificates from Pebble (Let's Encrypt's test CA),
by the same HTTP-01 flow as the node will use.

| What | Result |
| --- | --- |
| First certificates, both names | issued 31 s after the ACME account was registered |
| Automatic renewal (15-minute certificates) | started on schedule at two thirds of the lifetime; new certificate issued 18 s later and served by Traefik with no restart |
| Cluster stopped and started (Pebble forgets its state) | `k3d-up.sh edge` detected it; certificates ready 42 s later |
| Plain HTTP | 301 to the same path on HTTPS |
| Routes on the login name | the client endpoints only; `/internal/users`, `/actuator/health`, `/v3/api-docs`, `/loginx`, `/error` all 404 |
| Regression suite over HTTPS (three PKCE logins, nine journeys) | 82 requests, 73 assertions, 0 failed |
| PKCE login from outside (`login-check.sh`) | code, token with issuer `https://login.127.0.0.1.sslip.io`, accepted by the gateway |
| Gateway rolled during traffic, through Traefik | 0 of 2,640 requests dropped; p95 83 ms |
| Old pod still receiving requests after the new one is ready | about 1.5 s, inside the 10 s preStop pause |

- On the node: measure again with Let's Encrypt (#124, `docs/deploy.md` section 3).
- CV line: "Exposed the platform over HTTPS with automatically issued and renewed certificates
  (cert-manager, Let's Encrypt), with only two endpoints public; the whole flow is tested locally
  against Let's Encrypt's own test CA."

## Phase 5: secrets sealed into Git (#128)

On a fresh k3d cluster with secrets made the k3s way (`SECRETS=sealed`).

| What | Result |
| --- | --- |
| Controller install | 15 s |
| Generate and seal all 7 generated secrets, plus the bucket key | under 1 s; all 8 unsealed by the controller within 5 s of `apply` |
| Regression suite on generated secrets (none from `deploy/.env`) | 83 requests, 73 assertions, 0 failed |
| Rotations, each restarting what uses it one at a time | `paylink-db` 75 s, `paylink-auth-clients` 42 s, `paylink-momo-webhook` 21 s, signing key 11 s, OTP key 11 s |
| Regression suite after rotating all five | 82 requests, 73 assertions, 0 failed |
| Postgres connections | 76 at rest (seven pools of 10), 96 while rotating one service at a time, over 100 with all seven at once ("too many clients") |
| Controller key lost, then restored before reinstalling | refused while lost (certificate mismatch); all 8 opened in 4 s once restored |
| gitleaks over real sealed files | ciphertext allowed; a plain password in the same folder still reported |
| gitleaks path allowances (found here) | a planted GitHub token was missed under `src/test/` and `docs/portal/`; now reported in both. History rescanned: no findings |

- CV line: "Moved every Kubernetes secret into Git, sealed, generated per cluster and never copied
  from developer values. Every secret rotates with one command, rehearsed under the regression
  suite. Along the way, found and closed a gap that had hidden test and docs folders from the
  secret scanner."

## Phase 5: connection pools that fit a full rollout (#149)

Sampled every 200 ms with `load/connections.sh`. "Busy" means a connection in use (any state but
idle).

**Measured use, the most busy at once:**

| Database | p3 load on images (`p3on12161341`, 23,699 transfers) | k3d, 40 customers + 2 regression runs | Pool now |
| --- | --- | --- | --- |
| transfer_db | 10 (of 10) | 10 (of 10) | 10 |
| account_db | 5 | 5; 7 in a steady rerun | 10 |
| auth_db | 1 | 2 | 4 |
| momo_db, ghipss_db | 2 | 1 | 4 |
| notification_db, onboarding_db | not in p3 | 1 | 3 |

**All eight Deployments restarted at once, under 40 customers' load (k3d):**

| | Before (pools of 10, max 100) | After (sized pools, max 120) |
| --- | --- | --- |
| Postgres "too many clients" refusals | 91 | 0 |
| Pods that crash-looped on start-up | 2 (onboarding, transfer; 2 restarts each) | 0 |
| Connections at peak | 105 (over the limit) | 68 of 120 |
| Time for all eight to roll | 71 s | 41 s |
| Requests dropped | 1 of 7,799 | 0 of 7,498 |
| Connections held at rest | 76 | about 21 |

- Steady load, before and after: p95 53 ms and 56 ms. The smaller pools cost no latency.
- Budget from `helm-check.sh`, every app rolling and at its most pods: k3d 86 of 120, k3s 96 of 120.
- CV line: "Measured each service's database connection use under load and sized the pools from it.
  A full simultaneous redeploy went from 91 refused connections and crash-looping pods to none, and a
  CI check now keeps the pools within Postgres's limit."

## Phase 5: merging deploys, through Argo CD (#129)

Rehearsed on k3d (Argo CD 3.6.6), running the images CI published for `main`, from a deploy branch.

| | Measured |
| --- | --- |
| Install, Argo CD to ready | 94 s |
| Argo CD's memory in use (4 pods) | 343 MiB, of 960 MiB in limits |
| Regression suite on the Argo-managed cluster | 82 requests, 73 assertions, 0 failed |
| A change made by hand (scale, a deleted ConfigMap) undone | about 1 s |
| Roll back one app through Git to running (`rollback`), and forward again | 85 s and 81 s |
| A deploy that never gets ready (account-service crash-looping): requests over 6 minutes | 15,961, 0 dropped, p95 54 ms |
| The same, recovered by a revert on the branch | 118 s after the push; the old pod never stopped |
| Two builds of the same sources | byte-identical jars, so equal content keys |

**Merge to running.** Two halves: CI on `main` (tests, images, then the tag commit on `deploy/k3s`),
and the cluster (Argo CD sees the commit, the new pods get ready). From GitHub's job times and the
pods' Ready times.

| Merge | Apps | CI: merge to tag commit | Cluster: tag commit to all pods ready | Merge to running |
| --- | --- | --- | --- | --- |
| #152 (`11dcf2d`) | all 8 | 14.1 min on its clean attempt¹ | **2 min 24 s**: Argo CD started in 40 s; 7 apps ready, two at a time² | ≈ 16.5 min |
| #153 (`9f1e85f`) | account-service | ≈ 16.4 min had its one flaky job passed³ | not measured: the laptop was asleep⁴ | — |
| #155 (`da4a78e`) | all 8 | **16 min 34 s**, first attempt⁵ | **2 min 1 s**⁶ | **18 min 35 s** |

1. Docker Hub refused CI's anonymous pulls for three hours (401, then 429 "too many failed login
   attempts"); the run passed on its fourth attempt. That attempt took 12 min 55 s from start to
   the tag commit, plus the 72 s of unit tests it reused from the first.
2. Tag commit 23:16:06; Argo CD began syncing 23:16:46; the last pod Ready 23:18:30.
   account-service's pod from that deploy has been replaced since, so 7 of the 8 are measured.
3. All jobs but one passed on the first attempt (coverage done 10 min 52 s after the merge); one
   image job hit Maven Central's 429 and was rerun 20 minutes later. Publishing took 5 min 11 s.
4. The tag commit was pushed at 01:02; the laptop, and k3d with it, woke at 08:21. V5 itself ran in
   1.62 s on 2 million rows during that rollout.
5. Merge 17:15:29; integration tests 9 min 19 s; publishing the images 4 min 30 s; tag commit
   17:32:03. Recorded end to end by `deploy-timing.sh`, nothing rerun.
6. Tag commit 17:32:03; the last of the 8 pods Ready 17:34:04. Within 23 s of #152's.

- Where the time goes: about 9 of CI's 14 to 16 minutes are the integration tests and publishing
  the images. Argo CD adds at most its polling interval (60 s plus up to 30 s of jitter).
- A clean merge of every app takes about 18.5 minutes to running; the cluster's part is a steady
  2 minutes.
- Flaky outside services cost far more than the pipeline itself: two of three merges needed a
  rerun (Docker Hub, Maven Central), one of them for three hours.
- `deploy/scripts/deploy-timing.sh watch` records merges end to end in
  `~/.local/share/paylink/deploy-timing/timings.tsv`. It skips a deploy first seen more than 2
  minutes after its push (the laptop was asleep), and retries network failures.

## Phase 5: logins that survive a rollout (#147)

Logins back to back (the full PKCE flow through `https://login.127.0.0.1.sslip.io`,
`load/login-rollout.sh`) while auth-service rolled three times, on k3d.

| | Before: sessions in the pod (`lr12161847`) | After: sessions in Redis (`lr12161855`) |
| --- | --- | --- |
| Logins | 380 | 311 |
| Failed | **40** (10.5%) | **0** |
| When they failed | In bursts of about 3 s, one per rollout: while Traefik still sent requests to the old pod | — |
| Login time, p50 / p95 | 0.31 s / 0.49 s | 0.37 s / 0.56 s |

- Most failures came back to `/login?error` with the session lost; the rest lost the saved
  authorization request.
- The regression suite now runs without waiting for the old auth-service pod to go: two runs, 82 and
  83 requests, 73 assertions, 0 failed. The rate-limit journey ("ten transfer requests, then 429")
  passed through the gateway's own Redis user.
- Argo CD catching up eight apps whose every resource had changed: with ten syncs at a time the
  controller passed its 512 Mi and was OOMKilled 9 times without finishing; with two at a time it
  peaked at 140 Mi and all ten Applications were Synced and Healthy in about 6 minutes.
- Redis down: a login gets 503 with "try again in a minute", and service tokens and the JWKS keep
  working (`SessionsIT`). It happened for real once on k3d: a password with a stray newline made Redis
  refuse auth-service, and 2,298 logins got a clean 503, none a 500.

## Phase 5: a wallet's history at 2 million entries (#145)

On k3d with #126's volume: 2,023,204 ledger entries (379 MB) over 20,485 accounts, typical wallets
holding 50. `load/history.sh`: the first page of a random wallet's history through the gateway, 5
users for 60 s, as an ADMIN. Plans: `EXPLAIN (ANALYZE, BUFFERS)` of the page's two queries as
Hibernate sends them.

| | Before (`hi12162343`) | After (`hi12162356`) |
| --- | --- | --- |
| How a wallet's entries are found | Parallel sequential scan of the whole table, twice (page, count) | Index scan; the count reads only the index |
| A wallet's page query / count query | 35 ms / 36 ms | **0.08 ms / 0.09 ms** |
| History p95 through the gateway | 674 ms | **10.6 ms** |
| Median / p99 | 319 ms / 803 ms | 5.0 ms / 13.8 ms |
| Requests served (5 users, 60 s) | 850 (14/s) | 47,649 (794/s) |
| Failed | 0 | 0 |
| The busiest account (1 million entries): page / count | 141 ms / 53 ms | 0.07 ms / 39 ms |

The migration's cost, on the same data, with a rolled-back posting every 100 ms during the build:

| | Plain `CREATE INDEX` | `CREATE INDEX CONCURRENTLY` (V5) |
| --- | --- | --- |
| Build time | 0.98 s | 1.54 s |
| Slowest posting during the build | **983 ms** (blocked for the whole build) | 125 ms (median 84 ms) |
| Index size | 96 MB | 96 MB |

- The index was made by hand for the "after" run (the same SQL as V5) and dropped again, so V5
  itself runs when the merge deploys.
- After the deploy, with the index built by V5 through Flyway (1.62 s): p95 8.5 ms, median 4.9 ms,
  52,261 requests in 60 s, 0 failed (`hi12170822`).
- CV line: "Cut a wallet's transaction-history p95 from 674 ms to 11 ms at 2 million ledger
  entries with one composite index, built concurrently so payments kept posting during the
  migration."
