#!/usr/bin/env bash
# #59: one load run against a local stack, protections on or off. See load/README.md.
#
#   load/run.sh off      # transfer-service with rail retries and idempotency keys switched off
#   load/run.sh on       # the same load, the same seed, protections on
#
# Needs: the infrastructure up (docker compose -f deploy/docker-compose.yml up -d), the jars built
# (./mvnw install -DskipTests), deploy/.env and deploy/secrets from deploy/scripts/dev-secrets.sh,
# Java 21, docker, curl, jq, openssl. Starts its own auth-service, account-service, transfer-service and
# both simulators from their jars, and stops them when done: the ports must be free.
# Overrides: DURATION (10m), VUS (50), SEED (59), SETTLE_TIMEOUT (900 seconds).
# STACK=images (#121) starts the same services from their images (deploy/scripts/build-images.sh,
# IMAGE_TAG, default local) with ADR 006's memory limits, and records their memory every 10 seconds
# in memory.txt. IMAGE_CPUS (default 2, the k3s node's) caps each container's CPUs, which is also
# what each JVM sizes its threads and memory from; IMAGE_JAVA_OPTS is added to the image's JVM flags.
set -euo pipefail

# A laptop that sleeps mid-run freezes every service and leaves the run half-settled: keep it awake.
# GNOME's idle suspend obeys its own session inhibitor, logind's lid and power keys the systemd one.
if [[ -z ${PAYLINK_LOAD_INHIBITED:-} ]]; then
  awake_cmd=("$0" "$@")
  if command -v systemd-inhibit > /dev/null; then
    awake_cmd=(systemd-inhibit --what=sleep:idle:handle-lid-switch --who="PayLink load run"
               --why="Measuring transfers (#59)" "${awake_cmd[@]}")
  fi
  if command -v gnome-session-inhibit > /dev/null && [[ -n ${DBUS_SESSION_BUS_ADDRESS:-} ]]; then
    awake_cmd=(gnome-session-inhibit --inhibit suspend:idle --reason "PayLink load run (#59)" "${awake_cmd[@]}")
  fi
  exec env PAYLINK_LOAD_INHIBITED=1 "${awake_cmd[@]}"
fi

mode=${1:-}
if [[ "$mode" != on && "$mode" != off ]]; then
  echo "usage: $0 on|off" >&2
  exit 2
fi
DURATION=${DURATION:-10m}
VUS=${VUS:-50}
SEED=${SEED:-59}
SETTLE_TIMEOUT=${SETTLE_TIMEOUT:-900}
K6_IMAGE=${K6_IMAGE:-grafana/k6:2.4.0}
STACK=${STACK:-jars}
IMAGE_TAG=${IMAGE_TAG:-local}
IMAGE_CPUS=${IMAGE_CPUS:-2}
IMAGE_JAVA_OPTS=${IMAGE_JAVA_OPTS:-}
stack_note=""
[[ $STACK == images ]] && stack_note=" ($IMAGE_CPUS CPUs each${IMAGE_JAVA_OPTS:+, extra JVM flags: $IMAGE_JAVA_OPTS})"
[[ $STACK == jars || $STACK == images ]] || { echo "STACK is jars or images" >&2; exit 2; }
# Faults on both rails (docs/design/phase3-rails.md, "Measuring it").
FAULTS='{"failureRate": 0.15, "timeoutRate": 0.05, "latencyRate": 0.10, "latency": "2s", "duplicateCallbackRate": 0.05}'

root=$(cd "$(dirname "$0")/.." && pwd)
run="p3${mode}$(date -u +%m%d%H%M)"
work="$root/load/.work/$run"
results="$root/load/results/$run"
mkdir -p "$work/logs" "$results"
java=${JAVA_HOME:+$JAVA_HOME/bin/}java
compose=(docker compose -f "$root/deploy/docker-compose.yml")

log() { echo "[$(date +%H:%M:%S)] $*"; }
psql() { "${compose[@]}" exec -T postgres psql -U paylink -d transfer_db -v run="$run" "$@"; }
# Wall-clock seconds jump when the machine sleeps: such a run is not measured.
clock=$SECONDS
awake() { # most seconds a step may take
  if (( SECONDS - clock > $1 )); then
    log "The clock jumped $((SECONDS - clock))s: the machine slept. This run is not valid; run it again." >&2
    exit 1
  fi
  clock=$SECONDS
}
unsettled() { # narration pattern
  psql -tA -c "SELECT count(*) FROM transfer WHERE narration LIKE '$1'
               AND status IN ('PENDING', 'DEBITED', 'SENT') AND flagged_at IS NULL"
}

# --- Preconditions ---------------------------------------------------------------------------
"$java" -version 2>&1 | grep -q 'version "21' || { echo "Java 21 needed (set JAVA_HOME)" >&2; exit 1; }
"${compose[@]}" exec -T postgres pg_isready -q -U paylink || { echo "Postgres is not up: docker compose ... up -d" >&2; exit 1; }
for port in 9000 8081 8082 8085 8086 8185 8186; do
  if (exec 3<>"/dev/tcp/127.0.0.1/$port") 2>/dev/null; then
    echo "Port $port is in use: stop the service running there first" >&2
    exit 1
  fi
done
jar() { ls "$root/$1/target/"$(basename "$1")-[0-9]*.jar 2>/dev/null | head -1; }
for module in services/auth-service services/account-service services/transfer-service \
              simulators/momo-simulator simulators/ghipss-simulator; do
  if [[ $STACK == images ]]; then
    docker image inspect "paylink-$(basename "$module"):$IMAGE_TAG" > /dev/null 2>&1 \
      || { echo "No image for $module: deploy/scripts/build-images.sh" >&2; exit 1; }
  else
    [[ -n "$(jar "$module")" ]] || { echo "No jar for $module: ./mvnw install -DskipTests" >&2; exit 1; }
  fi
done
set -a
# shellcheck disable=SC1091
source "$root/deploy/.env"
set +a

# --- Start the stack -------------------------------------------------------------------------
pids=()
containers=()
stop() {
  # Containers first, gracefully, while their logs are still followed: a JVM asked to print
  # statistics on exit (IMAGE_JAVA_OPTS) gets them into logs/.
  if ((${#containers[@]})); then
    docker stop -t 30 "${containers[@]}" > /dev/null 2>&1 || true
    docker rm -f "${containers[@]}" > /dev/null 2>&1 || true
  fi
  for pid in "${pids[@]}"; do kill "$pid" 2>/dev/null || true; done
  wait 2>/dev/null || true
}
trap stop EXIT

start() { # module, then environment assignments
  local module=$1; shift
  local name; name=$(basename "$module")
  if [[ $STACK == images ]]; then
    # ADR 006's limits. Host networking keeps every URL the same as for the jars; the apps bind to
    # 127.0.0.1 as they do by default. Run as this user in group 0, as OpenShift would pick a UID,
    # so the container can read deploy/secrets (mode 700).
    local mem=512m env=()
    [[ $name == *-simulator ]] && mem=384m
    [[ $name == transfer-service ]] && mem=768m
    for assignment in "$@"; do env+=(-e "$assignment"); done
    if [[ -n $IMAGE_JAVA_OPTS ]]; then
      local base; base=$(docker image inspect "paylink-$name:$IMAGE_TAG" \
        --format '{{range .Config.Env}}{{println .}}{{end}}' | sed -n 's/^JAVA_TOOL_OPTIONS=//p')
      env+=(-e "JAVA_TOOL_OPTIONS=$base $IMAGE_JAVA_OPTS")
    fi
    docker rm -f "load-$name" > /dev/null 2>&1 || true
    docker run -d --name "load-$name" --network host --memory "$mem" --cpus "$IMAGE_CPUS" --user "$(id -u):0" \
      --env-file "$root/deploy/.env" -e SERVER_ADDRESS=127.0.0.1 \
      -v "$root/deploy/secrets:/secrets:ro" -e PAYLINK_AUTH_SIGNING_KEY=/secrets/auth-signing-key.pem \
      "${env[@]}" "paylink-$name:$IMAGE_TAG" > /dev/null
    containers+=("load-$name")
    docker logs -f "load-$name" > "$work/logs/$name.log" 2>&1 &
    pids+=($!)
    return
  fi
  # From the module's folder, like spring-boot:run, so ../../deploy/.env and the signing key resolve.
  (cd "$root/$module" && exec env "$@" "$java" -jar "$(jar "$module")" > "$work/logs/$name.log" 2>&1) &
  pids+=($!)
}
healthy() { # url, name
  for _ in $(seq 1 120); do
    curl -fs "$1" > /dev/null 2>&1 && return 0
    sleep 1
  done
  echo "$2 did not become healthy; see $work/logs" >&2
  exit 1
}

log "Run $run: protections $mode, $VUS users for $DURATION, seed $SEED, from $STACK$stack_note"
start services/auth-service
start simulators/momo-simulator PAYLINK_SIMULATOR_FAULTS_SEED="$SEED"
start simulators/ghipss-simulator PAYLINK_SIMULATOR_FAULTS_SEED="$SEED"
healthy http://localhost:9000/actuator/health auth-service
start services/account-service
healthy http://localhost:8081/actuator/health account-service
protections=$([[ $mode == on ]] && echo true || echo false)
start services/transfer-service PAYLINK_PROTECTIONS_ENABLED="$protections"
healthy http://localhost:8082/actuator/health transfer-service
healthy http://localhost:8185/admin/health momo-simulator
healthy http://localhost:8186/admin/health ghipss-simulator
log "Stack up"

# Transfers an earlier run left unsettled would be settled during this one, under its faults.
left=$(unsettled 'load %')
if [[ $left != 0 ]]; then
  log "$left transfers from earlier runs are unsettled; settling them first, faults off"
  deadline=$((SECONDS + SETTLE_TIMEOUT))
  while [[ $(unsettled 'load %') != 0 ]]; do
    (( SECONDS < deadline )) || { log "Earlier runs still unsettled after ${SETTLE_TIMEOUT}s" >&2; exit 1; }
    sleep 15
  done
  log "Earlier runs settled"
fi

# --- Customers: wallets, money, tokens -------------------------------------------------------
token() { # client, secret, scope
  curl -fs -u "$1:$2" -d grant_type=client_credentials -d scope="$3" http://localhost:9000/oauth2/token | jq -r .access_token
}
b64url() { openssl base64 -A | tr '+/' '-_' | tr -d '='; }
# Customer tokens signed with the local dev key, as auth-service would after a login: a load test
# cannot do 50 browser logins. Local only: this key exists only on this machine.
kid=$(curl -fs http://localhost:9000/oauth2/jwks | jq -r '.keys[0].kid')
customer_token() { # user id
  local now header payload signature
  now=$(date +%s)
  header=$(jq -cn --arg kid "$kid" '{alg: "RS256", typ: "JWT", kid: $kid}' | b64url)
  payload=$(jq -cn --arg sub "$1" --argjson now "$now" --arg jti "$(cat /proc/sys/kernel/random/uuid)" \
    '{iss: "http://localhost:9000", sub: $sub, aud: ["paylink-web"], scope: ["openid", "profile"],
      roles: ["CUSTOMER"], iat: $now, nbf: $now, exp: ($now + 7200), jti: $jti}' | b64url)
  signature=$(printf '%s.%s' "$header" "$payload" \
    | openssl dgst -sha256 -sign "$root/deploy/secrets/auth-signing-key.pem" | b64url)
  echo "$header.$payload.$signature"
}

onboarding=$(token onboarding-service "$ONBOARDING_SERVICE_CLIENT_SECRET" accounts.write)
ledger=$(token transfer-service "$TRANSFER_SERVICE_CLIENT_SECRET" internal.postings)
wallets='[]'
for i in $(seq 1 "$VUS"); do
  owner=$(cat /proc/sys/kernel/random/uuid)
  while true; do
    phone="+2332$(printf '%08d' $((RANDOM * 32768 + RANDOM)) | tail -c 8)"
    status=$(curl -s -o "$work/wallet.json" -w '%{http_code}' -H "Authorization: Bearer $onboarding" \
      -H 'Content-Type: application/json' http://localhost:8081/accounts \
      -d "$(jq -cn --arg phone "$phone" --arg owner "$owner" --arg name "Load Customer $i" \
            '{fullName: $name, phoneNumber: $phone, authUserId: $owner}')")
    [[ $status == 201 ]] && break
    [[ $status == 409 ]] || { echo "Opening a wallet: $status $(cat "$work/wallet.json")" >&2; exit 1; }
  done
  id=$(jq -r .id "$work/wallet.json")
  curl -fs -o /dev/null -H "Authorization: Bearer $ledger" -H 'Content-Type: application/json' \
    http://localhost:8081/internal/postings \
    -d "$(jq -cn --arg id "$id" --arg tx "$(cat /proc/sys/kernel/random/uuid)" \
          '{transferId: $tx, debitAccountId: "00000000-0000-0000-0000-000000000001", creditAccountId: $id,
            amount: 100000.00}')"
  wallets=$(jq -c --arg id "$id" --arg token "$(customer_token "$owner")" '. + [{id: $id, token: $token}]' <<< "$wallets")
done
# Open accounts only: a closed one is refused at once, which is not a fault.
jq -n --arg run "$run" --argjson wallets "$wallets" '{run: $run, wallets: $wallets, bankAccounts: [
  {bankCode: "300301", number: "1010000000011"}, {bankCode: "300301", number: "1010000000029"},
  {bankCode: "300302", number: "2020000000014"}, {bankCode: "300302", number: "2020000000022"},
  {bankCode: "300303", number: "3030000000017"}, {bankCode: "300303", number: "3030000000025"},
  {bankCode: "300304", number: "4040000000010"}]}' > "$work/setup.json"
log "$VUS wallets opened with GHS 100,000 each"

# --- Faults on, load ---------------------------------------------------------------------------
for port in 8185 8186; do
  curl -fs -o /dev/null -H 'Content-Type: application/json' -X POST "http://localhost:$port/admin/faults" -d "$FAULTS"
done
log "Faults on: $FAULTS"
clock=$SECONDS
if [[ $STACK == images ]]; then
  # Memory against each container's limit while the load runs and transfers settle.
  ( while sleep 10; do
      docker stats --no-stream --format '{{.Name}} {{.MemUsage}} {{.MemPerc}}' "${containers[@]}" \
        | sed "s/^/$(date -u +%H:%M:%S) /"
    done > "$results/memory.txt" 2>/dev/null ) &
  pids+=($!)
fi
docker run --rm --network host -u "$(id -u):$(id -g)" -v "$root/load:/load" \
  -e SETUP_FILE="/load/.work/$run/setup.json" -e SEED="$SEED" -e VUS="$VUS" -e DURATION="$DURATION" \
  "$K6_IMAGE" run --quiet --summary-export "/load/results/$run/k6-summary.json" /load/transfers.js \
  | tee "$results/k6.txt"
duration_seconds=$(( ${DURATION%m} * 60 ))
[[ $DURATION == *m ]] || duration_seconds=${DURATION%s}
awake $((duration_seconds + 120))

# --- Let every transfer settle (faults stay on), then measure ----------------------------------
log "Waiting for transfers to settle (up to ${SETTLE_TIMEOUT}s)"
deadline=$((SECONDS + SETTLE_TIMEOUT))
while true; do
  left=$(unsettled "load $run-%")
  awake 120
  [[ $left == 0 ]] && break
  if (( SECONDS > deadline )); then log "$left still unsettled; measuring anyway"; break; fi
  sleep 15
done

{
  echo "Run $run: protections $mode, $VUS users, $DURATION, seed $SEED, from $STACK$stack_note, $(docker run --rm "$K6_IMAGE" version | head -1)"
  echo "Commit $(git -C "$root" rev-parse --short HEAD); faults on both rails: $FAULTS"
  echo
  jq -r '.metrics | "Intents (transfers the script meant to make): \(.intents.count)",
    "  accepted (201/202): \(.intents_accepted.count // 0)",
    "  refused (4xx other than 409): \(.intents_refused.count // 0)",
    "  gave up after 4 attempts: \(.intents_gave_up.count // 0)",
    "Requests: \(.attempts.count); client retries: \(.client_retries.count // 0)",
    "Request duration ms: p50 \(.http_req_duration["p(50)"] | floor), p95 \(.http_req_duration["p(95)"] | floor), p99 \(.http_req_duration["p(99)"] | floor)"' \
    "$results/k6-summary.json"
  echo
  psql -f - < "$root/load/measure.sql"
  if [[ -s $results/memory.txt ]]; then
    echo
    echo "Peak memory per container (limit), from memory.txt:"
    awk '{ split($3, u, "MiB"); if (u[1] + 0 > peak[$2]) { peak[$2] = u[1] + 0; lim[$2] = $5; pct[$2] = $6 } }
         END { for (c in peak) printf "  %-24s %6.1f MiB of %s (%s)\n", c, peak[c], lim[c], pct[c] }' \
      "$results/memory.txt" | sort
  fi
} | tee "$results/measure.txt"
log "Results in load/results/$run"
