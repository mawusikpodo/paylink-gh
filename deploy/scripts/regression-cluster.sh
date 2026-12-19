#!/usr/bin/env bash
# The regression suite on the cluster, now (#132, docs/runbooks/regression.md): a copy of the Job
# Argo CD runs after each deploy (deploy/helm/paylink-regression), started by hand, then its result.
# Reports to GitHub like the deployed run, when the cluster has the token.
#
#   deploy/scripts/regression-cluster.sh        # KUBECONFIG, default ~/.kube/paylink-k3d
#
# Exits with the suite's result. The copy stays for its logs and is replaced by the next one.
set -euo pipefail
cd "$(dirname "$0")/../.."
eval "$(deploy/scripts/k8s-tools.sh env)"
export KUBECONFIG=${KUBECONFIG:-$HOME/.kube/paylink-k3d}
NS=paylink
log() { echo "[$(date +%H:%M:%S)] $*"; }

kubectl -n $NS get job regression > /dev/null 2>&1 \
  || { echo "No Job regression in $NS: Argo CD makes it after a sync of paylink-regression (docs/runbooks/regression.md)" >&2; exit 2; }
name=regression-manual
kubectl -n $NS delete job "$name" --ignore-not-found --wait=true > /dev/null

# The same pod, under a new name: without what the Job controller and Argo CD added to the original.
kubectl -n $NS get job regression -o json | jq --arg name "$name" '
  {apiVersion, kind,
   metadata: {name: $name, labels: (.metadata.labels + {"paylink.gh/run": "manual"})},
   spec: (.spec | del(.selector)
          | .template.metadata.labels |= with_entries(select(.key | test("controller-uid|job-name") | not)))}' \
  | kubectl -n $NS create -f - > /dev/null
log "Started job/$name"

until state=$(kubectl -n $NS get job "$name" -o jsonpath='{.status.succeeded}/{.status.failed}') \
      && [[ $state == 1/* || $state == */1 ]]; do
  sleep 5
done
pod=$(kubectl -n $NS get pods -l job-name="$name" -o name | head -1)
for c in wait otp; do kubectl -n $NS logs "$pod" -c "$c" | sed "s/^/  $c: /"; done
kubectl -n $NS logs "$pod" -c suite | grep -E '│ +(requests|assertions)|Result|Reported|GitHub|^ +[0-9]+\. ' || true
if [[ $state == 1/* ]]; then log "Passed"; else log "FAILED: kubectl -n $NS logs $pod -c suite"; exit 1; fi
