#!/usr/bin/env bash
# #147: do logins survive an auth-service rollout? Logins back to back (deploy/scripts/login-check.sh,
# the whole PKCE flow through the public login name) while auth-service is rolled ROLLS times, on the
# local cluster. Before #147 a login that straddled the old and the new pod failed; now every one
# should pass. Results in load/results/<run>/.
#
#   load/login-rollout.sh                  # 3 rollouts, with logins throughout
#   ROLLS=5 load/login-rollout.sh
#
# The login is the cluster's ADMIN (Secret paylink-auth-admin: regression/run.sh makes it locally).
set -euo pipefail
cd "$(dirname "$0")/.."
eval "$(deploy/scripts/k8s-tools.sh env)"
export KUBECONFIG=${KUBECONFIG:-$HOME/.kube/paylink-k3d}

ROLLS=${ROLLS:-3}
AUTH=${AUTH:-https://login.127.0.0.1.sslip.io}
export CA=${CA:-$HOME/.kube/paylink-k3d-ca.pem}
run=lr$(date +%m%d%H%M)
out=load/results/$run
mkdir -p "$out"
log() { echo "[$(date +%H:%M:%S)] $*" | tee -a "$out/timeline.txt" >&2; }

user=$(kubectl -n paylink get secret paylink-auth-admin -o jsonpath='{.data.username}' | base64 -d)
pass=$(kubectl -n paylink get secret paylink-auth-admin -o jsonpath='{.data.password}' | base64 -d)
[[ -n $user && -n $pass ]] || { echo "No ADMIN in paylink-auth-admin: run regression/run.sh once" >&2; exit 1; }

# Logins until told to stop: one line each, "<time> OK|FAIL <seconds> <why>".
logins() {
  while [[ ! -e $out/stop ]]; do
    local start end why status
    start=$(date +%s.%N)
    if why=$(printf '%s\n' "$pass" | deploy/scripts/login-check.sh "$AUTH" "$user" 2>&1 > /dev/null); then
      status=OK; why=""
    else
      status=FAIL; why=$(tail -1 <<< "$why")
    fi
    end=$(date +%s.%N)
    printf '%s %s %.2f %s\n' "$(date +%H:%M:%S)" "$status" "$(echo "$end - $start" | bc)" "$why" >> "$out/logins.txt"
  done
}

log "Run $run: logins against $AUTH while auth-service rolls $ROLLS times"
logins &
pid=$!
sleep 15
for i in $(seq 1 "$ROLLS"); do
  log "rollout restart auth-service ($i of $ROLLS)"
  kubectl -n paylink rollout restart deploy/auth-service > /dev/null
  kubectl -n paylink rollout status deploy/auth-service --timeout=5m > /dev/null
  # Until the old pod is gone, then a little more: the window that used to break logins.
  while (( $(kubectl -n paylink get pods -l app.kubernetes.io/name=auth-service --no-headers | wc -l) > 1 )); do
    sleep 1
  done
  log "rolled"
  sleep 15
done
touch "$out/stop"
wait "$pid"
rm -f "$out/stop"

ok=$(grep -c ' OK ' "$out/logins.txt" || true)
failed=$(grep -c ' FAIL ' "$out/logins.txt" || true)
log "logins: $((ok + failed)), failed: $failed"
grep ' FAIL ' "$out/logins.txt" | head -5 >&2 || true
(( failed == 0 ))
