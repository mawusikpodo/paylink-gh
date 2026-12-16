#!/usr/bin/env bash
# #125: does a deploy drop requests? Steady traffic through the gateway (load/rollout.js) while
# api-gateway, account-service and transfer-service are rolled one after another, on the local
# cluster (deploy/scripts/k3d-up.sh). The charts' answer: maxUnavailable 0, readiness probes, a
# preStop pause and Spring Boot's graceful shutdown. Results in load/results/<run>/.
# Through the public names over HTTPS (#127), as a customer would: Traefik is in the path.
#
#   load/rollout.sh                 # 40 customers, 4 minutes
#   CUSTOMERS=20 DURATION=3m load/rollout.sh
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
K6_IMAGE=${K6_IMAGE:-grafana/k6:2.4.0}
CUSTOMERS=${CUSTOMERS:-40}
DURATION=${DURATION:-4m}
ROLL=${ROLL-api-gateway account-service transfer-service}   # ROLL="" rolls nothing
run="ro$(date -u +%m%d%H%M%S)"
work="$root/load/.work/$run"
results="$root/load/results/$run"
mkdir -p "$work" "$results"; chmod 700 "$work"
log() { echo "[$(date +%H:%M:%S)] $*" | tee -a "$results/timeline.txt"; }
eval "$("$root/deploy/scripts/k8s-tools.sh" env)"
export KUBECONFIG=${KUBECONFIG_K3D:-$HOME/.kube/paylink-k3d}
kubectl -n paylink get deploy api-gateway > /dev/null 2>&1 || { echo "No local cluster: run deploy/scripts/k3d-up.sh" >&2; exit 1; }
set -a; source "$root/deploy/.env"; set +a
GATEWAY=https://api.127.0.0.1.sslip.io AUTH=https://login.127.0.0.1.sslip.io
cp "${LOCAL_CA:-$HOME/.kube/paylink-k3d-ca.pem}" "$work/ca.pem"
curl() { command curl --cacert "$work/ca.pem" "$@"; }

# --- Customers: as load/run.sh does (wallets through the internal API, tokens signed locally) ----
token() { curl -fs -u "$1:$2" -d grant_type=client_credentials -d scope="$3" "$AUTH/oauth2/token" | jq -r .access_token; }
b64url() { openssl base64 -A | tr '+/' '-_' | tr -d '='; }
kid=$(curl -fs "$AUTH/oauth2/jwks" | jq -r '.keys[0].kid')
customer_token() {
  local now header payload signature
  now=$(date +%s)
  header=$(jq -cn --arg kid "$kid" '{alg: "RS256", typ: "JWT", kid: $kid}' | b64url)
  payload=$(jq -cn --arg iss "$AUTH" --arg sub "$1" --argjson now "$now" --arg jti "$(cat /proc/sys/kernel/random/uuid)" \
    '{iss: $iss, sub: $sub, aud: ["paylink-web"], scope: ["openid", "profile"],
      roles: ["CUSTOMER"], iat: $now, nbf: $now, exp: ($now + 7200), jti: $jti}' | b64url)
  signature=$(printf '%s.%s' "$header" "$payload" | openssl dgst -sha256 -sign "$root/deploy/secrets/auth-signing-key.pem" | b64url)
  echo "$header.$payload.$signature"
}
onboarding=$(token onboarding-service "$ONBOARDING_SERVICE_CLIENT_SECRET" accounts.write)
ledger=$(token transfer-service "$TRANSFER_SERVICE_CLIENT_SECRET" internal.postings)
wallets='[]'
for i in $(seq 1 "$CUSTOMERS"); do
  owner=$(cat /proc/sys/kernel/random/uuid)
  while true; do
    phone="+2332$(printf '%08d' $((RANDOM * 32768 + RANDOM)) | tail -c 8)"
    status=$(curl -s -o "$work/wallet.json" -w '%{http_code}' -H "Authorization: Bearer $onboarding" \
      -H 'Content-Type: application/json' http://localhost:8081/accounts \
      -d "$(jq -cn --arg phone "$phone" --arg owner "$owner" --arg name "Rollout Customer $i" \
            '{fullName: $name, phoneNumber: $phone, authUserId: $owner}')")
    [[ $status == 201 ]] && break
    [[ $status == 409 ]] || { echo "Opening a wallet: $status $(cat "$work/wallet.json")" >&2; exit 1; }
  done
  id=$(jq -r .id "$work/wallet.json")
  curl -fs -o /dev/null -H "Authorization: Bearer $ledger" -H 'Content-Type: application/json' \
    http://localhost:8081/internal/postings \
    -d "$(jq -cn --arg id "$id" --arg tx "$(cat /proc/sys/kernel/random/uuid)" \
          '{transferId: $tx, debitAccountId: "00000000-0000-0000-0000-000000000001", creditAccountId: $id, amount: 1000.00}')"
  wallets=$(jq -c --arg id "$id" --arg token "$(customer_token "$owner")" '. + [{id: $id, token: $token}]' <<< "$wallets")
done
(umask 077 && jq -n --arg run "$run" --argjson wallets "$wallets" '{run: $run, wallets: $wallets}' > "$work/setup.json")
log "Run $run: $CUSTOMERS customers for $DURATION; rolling: $ROLL"

# --- Load, and the rollouts during it ------------------------------------------------------------
docker run --rm --network host -u "$(id -u):$(id -g)" -v "$root/load:/load" \
  -e SETUP_FILE="/load/.work/$run/setup.json" -e DURATION="$DURATION" \
  -e GATEWAY="$GATEWAY" -e SSL_CERT_FILE="/load/.work/$run/ca.pem" \
  "$K6_IMAGE" run --quiet --summary-export "/load/results/$run/k6-summary.json" /load/rollout.js \
  > "$results/k6.txt" 2>&1 &
k6=$!
sleep 30
for d in $ROLL; do
  log "rollout restart $d"
  kubectl -n paylink rollout restart "deploy/$d" > /dev/null
  kubectl -n paylink rollout status "deploy/$d" --timeout=10m > /dev/null
  log "  $d rolled"
  sleep 20
done
status=0; wait $k6 || status=$?
jq -r '"requests: \(.metrics.http_reqs.count), dropped: \(.metrics.dropped.count // 0), rate-limited: \(.metrics.rate_limited.count // 0), p95: \(.metrics.http_req_duration["p(95)"] | floor) ms, max: \(.metrics.http_req_duration.max | floor) ms"' \
  "$results/k6-summary.json" | tee -a "$results/timeline.txt"
grep "dropped " "$results/k6.txt" | head -20 || true
exit $status
