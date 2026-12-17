#!/usr/bin/env bash
# #145: how fast is a wallet's history, at the local cluster's volume? Two measurements, saved in
# load/results/<run>/:
#   plans.txt   EXPLAIN (ANALYZE, BUFFERS) of the history page's two queries, as Hibernate sends them
#               (the page, newest first, and its count), for a wallet and for the busiest account
#   k6.txt      the first page of a random wallet's history through the gateway: VUS users for
#               DURATION, as the ADMIN from paylink-auth-admin. Its p95 is the number to compare
#
#   load/history.sh                  # VUS=5 DURATION=60s
#   LABEL=after load/history.sh      # a word for the results' timeline
#
# Needs the local cluster (deploy/scripts/k3d-up.sh) with a large ledger, e.g. #126's 2 million
# entries, and Docker for k6.
set -euo pipefail
cd "$(dirname "$0")/.."
eval "$(deploy/scripts/k8s-tools.sh env)"
export KUBECONFIG=${KUBECONFIG:-$HOME/.kube/paylink-k3d}

AUTH=${AUTH:-https://login.127.0.0.1.sslip.io}
API=${API:-https://api.127.0.0.1.sslip.io}
export CA=${CA:-$HOME/.kube/paylink-k3d-ca.pem}
VUS=${VUS:-5} DURATION=${DURATION:-60s} K6_IMAGE=${K6_IMAGE:-grafana/k6:2.4.0}
run=hi$(date +%m%d%H%M)
out=load/results/$run
work=$(mktemp -d); trap 'rm -rf "$work"' EXIT
mkdir -p "$out"
log() { echo "[$(date +%H:%M:%S)] $*" | tee -a "$out/timeline.txt" >&2; }
sql() { kubectl -n paylink exec -i postgres-0 -- sh -c 'psql -U "$POSTGRES_USER" -d account_db -v ON_ERROR_STOP=1 -At' ; }

log "Run $run${LABEL:+ ($LABEL)}: history through $API, $VUS users for $DURATION"
sql <<< "SELECT 'ledger: ' || count(*) || ' entries, ' || pg_size_pretty(pg_total_relation_size('ledger_entry'))
         || '; indexes: ' || (SELECT string_agg(indexname, ', ' ORDER BY indexname) FROM pg_indexes WHERE tablename = 'ledger_entry')
         FROM ledger_entry" | tee -a "$out/timeline.txt"

# Wallets with a typical history (50 entries), chosen at random; and the busiest account.
sql <<< "SELECT account_id FROM ledger_entry GROUP BY account_id HAVING count(*) = 50 ORDER BY random() LIMIT 2000" > "$work/wallets.txt"
[[ -s $work/wallets.txt ]] || { echo "No wallet with 50 entries: is the large ledger loaded?" >&2; exit 1; }
wallet=$(head -1 "$work/wallets.txt")
busiest=$(sql <<< "SELECT account_id FROM ledger_entry GROUP BY account_id ORDER BY count(*) DESC LIMIT 1")

# The queries as Hibernate sends them for findByAccountId(id, PageRequest.of(0, 20, newestFirst)).
for target in "wallet $wallet" "busiest $busiest"; do
  read -r what id <<< "$target"
  {
    echo "== $what account $id: the page"
    sql <<< "EXPLAIN (ANALYZE, BUFFERS) SELECT id, account_id, amount, balance_after, created_at, direction, posting_type, transfer_id
             FROM ledger_entry WHERE account_id = '$id' ORDER BY created_at DESC, id DESC OFFSET 0 ROWS FETCH FIRST 20 ROWS ONLY"
    echo "== $what account $id: the count"
    sql <<< "EXPLAIN (ANALYZE, BUFFERS) SELECT count(id) FROM ledger_entry WHERE account_id = '$id'"
  } >> "$out/plans.txt"
done
grep -E "^==|Execution Time|Scan" "$out/plans.txt" | sed 's/^ *//' | tee -a "$out/timeline.txt" >&2

user=$(kubectl -n paylink get secret paylink-auth-admin -o jsonpath='{.data.username}' | base64 -d)
kubectl -n paylink get secret paylink-auth-admin -o jsonpath='{.data.password}' | base64 -d \
  | TOKEN_FILE="$work/token" deploy/scripts/login-check.sh "$AUTH" "$user" > /dev/null
cp "$CA" "$work/ca.pem"

log "k6: $VUS users for $DURATION"
docker run --rm --network host -u "$(id -u):$(id -g)" -v "$work:/work:ro" -v "$PWD/load:/load:ro" \
  -e API="$API" -e VUS="$VUS" -e DURATION="$DURATION" -e SSL_CERT_FILE=/work/ca.pem \
  "$K6_IMAGE" run --quiet /load/history.js 2>&1 | tee "$out/k6.txt" | grep -E "checks|http_req_duration|http_reqs|http_req_failed" >&2
log "Results in $out"
