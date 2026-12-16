# Load runs (#59)

What the Phase 3 protections are worth, measured: the same load against the same faulty rails, once
with rail retries and idempotency keys switched off and once with them on. The numbers go in
[`docs/metrics.md`](../docs/metrics.md); each run's raw output stays in `results/<run>/`.

## The load

- 50 customers, each with a wallet holding GHS 100,000, for 10 minutes (`transfers.js`).
- Each one sends transfers one after another, 0.5 to 1.5 s apart: 40% to another customer's wallet,
  35% to a MoMo number, 25% to an open account at a GhIPSS bank. GHS 1.00 to 50.00.
- Like a phone on a bad network: a request with no answer in 3 s, a 5xx or a 409 (the first attempt
  still running) is sent again with the same `Idempotency-Key`, up to 4 times, waiting 1, 2 and 4 s.
- Both rails: 15% `5xx`, 5% timeouts, 2 s latency on 10% of calls, 5% duplicate MoMo callbacks.
- Seed 59 for the script's choices and for both simulators' fault draws
  (`PAYLINK_SIMULATOR_FAULTS_SEED`). The draws come in the same order in both runs; which request
  meets which draw still depends on timing, so two runs are alike, not identical.

"Protections off" is `PAYLINK_PROTECTIONS_ENABLED=false` on transfer-service: each rail call is tried
once, and `Idempotency-Key` is ignored. Breakers, bulkheads, time limits, the dispatch job and
reconciliation stay on in both runs.

## What is measured

After the load, the script waits until no transfer of the run is PENDING, DEBITED or SENT (faults
still on; up to 15 minutes), then reads `transfer_db` (`measure.sql`). Every transfer carries the
narration `load <intent>`, so the transfers made for one intended transfer can be counted.

- **Failed transfers (%)**: intents that did not end with a `COMPLETED` transfer, out of all intents
  the script started (k6's `intents`). Includes those the script gave up on.
- **Duplicate debits**: transfers beyond the first, for the same intent, whose money left the wallet
  and stayed gone (`COMPLETED`, or still `SENT`, `DEBITED` or `PENDING`). A retry the server did not
  recognise as a retry makes one.

## Running it

```bash
docker compose -f deploy/docker-compose.yml up -d postgres redis kafka
deploy/scripts/dev-secrets.sh                  # once: secrets and the signing key
./mvnw install -DskipTests                     # the jars the script starts
load/run.sh off                                # about 25 minutes
load/run.sh on                                 # about 25 minutes
```

The script needs Java 21, Docker, curl, jq and openssl, and the ports of auth-service, account-service,
transfer-service and both simulators free: it starts them itself, from their jars, and stops them at
the end. `DURATION`, `VUS` and `SEED` override the defaults, for example `DURATION=1m VUS=5` for a quick
check.

The script keeps the machine from sleeping while it runs (`gnome-session-inhibit` for GNOME's idle
suspend, `systemd-inhibit` for the rest): a sleep freezes every service mid-run. Plug a laptop in. If the clock jumps anyway, the run stops and says it is not valid. Transfers an
earlier run left unsettled are settled first, with faults off, so no run inherits another's backlog.

Customer tokens are signed with the local development key in `deploy/secrets/`, as auth-service
would sign them after a login. That only works against a local stack with that key.

### From the images (#121)

```bash
deploy/scripts/build-images.sh                 # after ./mvnw install -DskipTests
STACK=images load/run.sh on
```

The same five services start from their images instead of their jars, with ADR 006's memory limits
(512 MiB, 768 MiB for transfer-service, 384 MiB for the simulators). Each gets `IMAGE_CPUS` CPUs,
2 by default like the k3s node. Their memory is sampled every 10 seconds into `memory.txt`, and the
peaks are added to `measure.txt`. `IMAGE_JAVA_OPTS` adds JVM flags, for example
`-XX:NativeMemoryTracking=summary -XX:+UnlockDiagnosticVMOptions -XX:+PrintNMTStatistics`: the
containers stop gracefully, so the breakdown lands at the end of `logs/<service>.log` under
`load/.work/<run>/`.

## Requests dropped during a deploy (#125)

`load/rollout.sh` runs on the local cluster (`docs/runbooks/local-cluster.md`). Each of 40 customers
reads their balance through the gateway every second, and sends a GHS 1.00 wallet transfer every
8th second, under the gateway's limit. Meanwhile api-gateway, account-service and transfer-service
are rolled one after another. Nothing is retried. A 5xx, a closed connection or a timeout counts as
dropped, and k6 fails the run if anything was (`load/rollout.js`).

`ROLL`, `CUSTOMERS` and `DURATION` change what is rolled and for how long. Results go to
`results/ro<run>/`: `timeline.txt` (when each rollout started and finished, plus the totals) and
`k6.txt` (every dropped request, with its time).
