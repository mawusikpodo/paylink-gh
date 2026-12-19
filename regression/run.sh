#!/usr/bin/env bash
# #86: the regression suite, the main journeys through the gateway, against a local stack.
# See docs/runbooks/regression.md.
#
#   regression/run.sh
#
# Needs: the jars built (./mvnw install -DskipTests), deploy/.env and deploy/secrets from
# deploy/scripts/dev-secrets.sh, Java 21, Docker, curl, python3. Starts Postgres, Redis and Kafka
# (docker compose) if they are not up, then the gateway, auth-, account-, transfer- and
# onboarding-service and both simulators from their jars, and stops those when done: their ports
# must be free. Results go to regression/results/<run>/ (JUnit XML and the console report).
# KEEP_RUNNING=1 keeps the stack up after the suite, for a walk-through by hand (UAT), until Ctrl-C.
#
# STACK=k3d runs the same journeys against the local cluster (deploy/scripts/k3d-up.sh) instead of
# the jars, through its public names over HTTPS (#127): https://api.127.0.0.1.sslip.io and
# https://login.127.0.0.1.sslip.io, trusting Pebble's root. account-service's internal API (the
# suite's setup) stays on localhost:8081. auth-service restarts once, to create this run's ADMIN.
#
# STACK=env ENV_FILE=<file> (#132) starts nothing: a deployed environment, from KEY=value lines
# (regression/environment.example). Anything reachable from here works, e.g. through
# kubectl port-forward. On the cluster itself, after each deploy, the suite runs as a Job
# (deploy/helm/paylink-regression, docs/runbooks/regression.md).
set -euo pipefail

NEWMAN_IMAGE=${NEWMAN_IMAGE:-postman/newman:6.1.3-alpine}
OTP_READER_PORT=${OTP_READER_PORT:-8899}

root=$(cd "$(dirname "$0")/.." && pwd)
run="r$(date -u +%m%d%H%M%S)"
work="$root/regression/.work/$run"
results="$root/regression/results/$run"
mkdir -p "$work/logs" "$results"
chmod 700 "$work"
java=${JAVA_HOME:+$JAVA_HOME/bin/}java
compose=(docker compose -f "$root/deploy/docker-compose.yml")
STACK=${STACK:-jars}
gateway=http://localhost:8080 auth=http://localhost:9000 newman_ca=()
account_service=http://localhost:8081 otp_reader=http://localhost:$OTP_READER_PORT

log() { echo "[$(date +%H:%M:%S)] $*"; }

# --- The cluster (STACK=k3d) -----------------------------------------------------------------
if [[ $STACK == k3d ]]; then
  eval "$("$root/deploy/scripts/k8s-tools.sh" env)"
  export KUBECONFIG=${KUBECONFIG_K3D:-$HOME/.kube/paylink-k3d}
  kubectl -n paylink get deploy api-gateway > /dev/null 2>&1 \
    || { echo "No local cluster: run deploy/scripts/k3d-up.sh" >&2; exit 1; }
  if (exec 3<>"/dev/tcp/127.0.0.1/$OTP_READER_PORT") 2>/dev/null; then
    echo "Port $OTP_READER_PORT is in use: stop what runs there first" >&2; exit 1
  fi
  set -a; source "$root/deploy/.env"; set +a
  pids=()
  stop() {
    for pid in "${pids[@]}"; do kill "$pid" 2>/dev/null || true; done
    wait 2>/dev/null || true
  }
  trap stop EXIT
  if [[ $(kubectl -n paylink get secret paylink-auth-admin -o jsonpath='{.metadata.ownerReferences[0].kind}' 2>/dev/null) == SealedSecret ]]; then
    # Secrets sealed for the cluster (#128): its own ADMIN, generated with it. The controller would
    # undo a change to the Secret, so the suite logs in as that ADMIN. Read from the cluster into
    # this run's private environment file only.
    admin_username=$(kubectl -n paylink get secret paylink-auth-admin -o jsonpath='{.data.username}' | base64 -d)
    admin_password=$(kubectl -n paylink get secret paylink-auth-admin -o jsonpath='{.data.password}' | base64 -d)
    # And the clients' secrets are the cluster's, not deploy/.env's.
    TRANSFER_SERVICE_CLIENT_SECRET=$(kubectl -n paylink get secret paylink-auth-clients -o jsonpath='{.data.transfer-service}' | base64 -d)
    DEMO_PARTNER_CLIENT_SECRET=$(kubectl -n paylink get secret paylink-auth-clients -o jsonpath='{.data.demo-partner}' | base64 -d)
    log "Run $run: k3d, sealed secrets: the cluster's ADMIN"
  else
    admin_username="regression-$run@paylink.test"
    admin_password=$(openssl rand -hex 16)
    log "Run $run: k3d, auth-service restarting with this run's ADMIN"
    # From stdin, so the password never sits on a command line.
    printf 'username=%s\npassword=%s\n' "$admin_username" "$admin_password" \
      | kubectl -n paylink create secret generic paylink-auth-admin --from-env-file=/dev/stdin \
          --dry-run=client -o yaml | kubectl apply -f - > /dev/null
    kubectl -n paylink rollout restart deploy/auth-service > /dev/null
    # No wait for the old pod to go (#147): a login started on it finishes on the new one, since the
    # sessions are in Redis. Both pods check passwords against the same database.
    kubectl -n paylink rollout status deploy/auth-service --timeout=5m > /dev/null
  fi
  # The one-time codes: onboarding-service's log, from now on, into the file otp-reader.py reads.
  kubectl -n paylink logs -f deploy/onboarding-service --since=1s > "$work/logs/onboarding-service.log" 2>&1 &
  pids+=($!)
  python3 "$root/regression/otp-reader.py" "$work/logs/onboarding-service.log" "$OTP_READER_PORT" &
  pids+=($!)
  gateway=https://api.127.0.0.1.sslip.io auth=https://login.127.0.0.1.sslip.io
  cp "${LOCAL_CA:-$HOME/.kube/paylink-k3d-ca.pem}" "$work/ca.pem"
  newman_ca=(--ssl-extra-ca-certs ".work/$run/ca.pem")
  for url in "$gateway" "$auth/oauth2/jwks" http://localhost:8081; do
    for _ in $(seq 1 60); do curl -s --cacert "$work/ca.pem" -o /dev/null "$url" && break; sleep 1; done
  done
  log "Stack up (k3d)"
fi

# --- A deployed environment, from a file (STACK=env) ------------------------------------------
if [[ $STACK == env ]]; then
  [[ -n ${ENV_FILE:-} && -r $ENV_FILE ]] || { echo "STACK=env needs ENV_FILE, a readable file (regression/environment.example)" >&2; exit 2; }
  # Read, not sourced: the file holds values, never commands.
  declare -A e=()
  while IFS= read -r line || [[ -n $line ]]; do
    [[ $line =~ ^[[:space:]]*(#|$) ]] && continue
    [[ $line =~ ^([A-Z_]+)=(.*)$ ]] || { echo "$ENV_FILE: not KEY=value: ${line%%=*}=..." >&2; exit 2; }
    e[${BASH_REMATCH[1]}]=${BASH_REMATCH[2]}
  done < "$ENV_FILE"
  for k in GATEWAY_URL AUTH_URL ACCOUNT_SERVICE_URL OTP_READER_URL ADMIN_USERNAME ADMIN_PASSWORD \
           LEDGER_CLIENT_SECRET PARTNER_CLIENT_SECRET; do
    [[ -n ${e[$k]:-} ]] || { echo "$ENV_FILE: no $k" >&2; exit 2; }
  done
  gateway=${e[GATEWAY_URL]} auth=${e[AUTH_URL]}
  account_service=${e[ACCOUNT_SERVICE_URL]} otp_reader=${e[OTP_READER_URL]}
  admin_username=${e[ADMIN_USERNAME]} admin_password=${e[ADMIN_PASSWORD]}
  TRANSFER_SERVICE_CLIENT_SECRET=${e[LEDGER_CLIENT_SECRET]} DEMO_PARTNER_CLIENT_SECRET=${e[PARTNER_CLIENT_SECRET]}
  if [[ -n ${e[CA_FILE]:-} ]]; then
    cp "${e[CA_FILE]}" "$work/ca.pem"
    newman_ca=(--ssl-extra-ca-certs ".work/$run/ca.pem")
  fi
  unset e
  log "Run $run: the deployed environment in $ENV_FILE ($gateway)"
fi

# --- Preconditions ---------------------------------------------------------------------------
if [[ $STACK == jars ]]; then
"$java" -version 2>&1 | grep -q 'version "21' || { echo "Java 21 needed (set JAVA_HOME)" >&2; exit 1; }
[[ -f "$root/deploy/.env" && -f "$root/deploy/secrets/auth-signing-key.pem" ]] \
  || { echo "No local secrets: run deploy/scripts/dev-secrets.sh" >&2; exit 1; }
for port in 8080 8180 9000 8081 8082 8083 8085 8086 8185 8186 "$OTP_READER_PORT"; do
  if (exec 3<>"/dev/tcp/127.0.0.1/$port") 2>/dev/null; then
    echo "Port $port is in use: stop what runs there first" >&2
    exit 1
  fi
done
jar() { ls "$root/$1/target/"$(basename "$1")-[0-9]*.jar 2>/dev/null | head -1; }
modules=(services/auth-service services/account-service services/transfer-service services/onboarding-service
         services/api-gateway simulators/momo-simulator simulators/ghipss-simulator)
for module in "${modules[@]}"; do
  [[ -n "$(jar "$module")" ]] || { echo "No jar for $module: ./mvnw install -DskipTests" >&2; exit 1; }
done
set -a
# shellcheck disable=SC1091
source "$root/deploy/.env"
set +a

log "Run $run: infrastructure"
"${compose[@]}" up -d --wait postgres redis kafka > "$work/logs/compose.log" 2>&1 \
  || { cat "$work/logs/compose.log" >&2; exit 1; }

# --- Start the stack -------------------------------------------------------------------------
pids=()
stop() {
  for pid in "${pids[@]}"; do kill "$pid" 2>/dev/null || true; done
  wait 2>/dev/null || true
}
trap stop EXIT

start() { # module, then environment assignments
  local module=$1; shift
  local name; name=$(basename "$module")
  # From the module's folder, like spring-boot:run, so ../../deploy/.env and the signing key resolve.
  (cd "$root/$module" && exec env "$@" "$java" -jar "$(jar "$module")" > "$work/logs/$name.log" 2>&1) &
  pids+=($!)
}
healthy() { # url, name
  for _ in $(seq 1 120); do
    curl -fs "$1" > /dev/null 2>&1 && return 0
    sleep 1
  done
  echo "$2 did not become healthy; see $work/logs/$2.log" >&2
  exit 1
}

# An ADMIN for this run only: auth-service creates it at start-up if it does not exist.
admin_username="regression-$run@paylink.test"
admin_password=$(openssl rand -hex 16)

start services/auth-service PAYLINK_ADMIN_USERNAME="$admin_username" PAYLINK_ADMIN_PASSWORD="$admin_password"
start simulators/momo-simulator
start simulators/ghipss-simulator
healthy http://localhost:9000/actuator/health auth-service
start services/account-service
healthy http://localhost:8081/actuator/health account-service
# GhIPSS sends no callbacks: check SENT bank transfers every 2 s, not 15, so the suite need not wait.
start services/transfer-service GHIPSS_POLL_INTERVAL=2s
start services/onboarding-service
start services/api-gateway
healthy http://localhost:8082/actuator/health transfer-service
healthy http://localhost:8083/actuator/health onboarding-service
healthy http://localhost:8180/actuator/health api-gateway
healthy http://localhost:8185/admin/health momo-simulator
healthy http://localhost:8186/admin/health ghipss-simulator
python3 "$root/regression/otp-reader.py" "$work/logs/onboarding-service.log" "$OTP_READER_PORT" &
pids+=($!)
log "Stack up"
fi

# --- The suite -------------------------------------------------------------------------------
# Secrets go in a file only this user can read, not on a command line.
(umask 077 && cat > "$work/environment.json") <<EOF
{"name": "local stack ($STACK), run $run", "values": [
  {"key": "gateway", "value": "$gateway"},
  {"key": "auth", "value": "$auth"},
  {"key": "accountService", "value": "$account_service"},
  {"key": "otpReader", "value": "$otp_reader"},
  {"key": "adminUsername", "value": "$admin_username"},
  {"key": "adminPassword", "value": "$admin_password"},
  {"key": "ledgerClient", "value": "transfer-service"},
  {"key": "ledgerSecret", "value": "$TRANSFER_SERVICE_CLIENT_SECRET"},
  {"key": "partnerClient", "value": "demo-partner"},
  {"key": "partnerSecret", "value": "$DEMO_PARTNER_CLIENT_SECRET"}
]}
EOF

log "Newman ($NEWMAN_IMAGE)"
status=0
docker run --rm --network host -u "$(id -u):$(id -g)" -v "$root/regression:/etc/newman" "$NEWMAN_IMAGE" \
  run paylink.postman_collection.json \
  --environment ".work/$run/environment.json" \
  --working-dir /etc/newman \
  --reporters cli,junit --reporter-junit-export "results/$run/junit.xml" \
  --color off --no-insecure-file-read "${newman_ca[@]}" \
  | tee "$results/newman.txt" || status=$?
if [[ $STACK == k3d ]]; then
  for d in auth-service account-service transfer-service onboarding-service notification-service \
           api-gateway momo-simulator ghipss-simulator; do
    kubectl -n paylink logs "deploy/$d" --since=10m > "$work/logs/$d.log" 2>&1 || true
  done
fi
cp "$work/logs/"*.log "$results/" 2>/dev/null || true
if (( status == 0 )); then log "Passed. Results in regression/results/$run"; else log "FAILED. Results in regression/results/$run"; fi
# UAT (docs/uat/): leave the stack up to walk the journeys by hand in Postman.
if [[ ${KEEP_RUNNING:-} == 1 ]]; then
  log "KEEP_RUNNING=1: the stack stays up. In Postman, import regression/paylink.postman_collection.json"
  log "and regression/.work/$run/environment.json, then run the folders one request at a time. Ctrl-C stops it."
  wait
fi
exit $status
