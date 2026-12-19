#!/usr/bin/env bash
# A read-only kubeconfig for support (#130): the ServiceAccount support (deploy/cluster/support-rbac.yaml),
# with a token that expires. Made with the admin kubeconfig; nothing long-lived is stored.
#
#   deploy/scripts/support-kubeconfig.sh [hours]     # default 8; writes ~/.kube/<cluster>-support
#   KUBECONFIG=~/.kube/paylink-k3d-support kubectl -n paylink get pods       # works
#   KUBECONFIG=~/.kube/paylink-k3d-support kubectl -n paylink get secrets    # Forbidden
#
# KUBECONFIG names the admin kubeconfig to start from (default ~/.kube/paylink-k3d). Run it again for
# a new token; delete the file to end access early, or the ServiceAccount to end every token at once.
set -euo pipefail
cd "$(dirname "$0")/../.."
eval "$(deploy/scripts/k8s-tools.sh env)"
hours=${1:-8}
[[ $hours =~ ^[0-9]+$ ]] && (( hours >= 1 && hours <= 24 )) || { echo "usage: $0 [hours, 1 to 24]" >&2; exit 2; }
admin=${KUBECONFIG:-$HOME/.kube/paylink-k3d}
out=${admin%.yaml}-support
export KUBECONFIG=$admin

kubectl apply -f deploy/cluster/support-rbac.yaml > /dev/null
context=$(kubectl config current-context)
cluster=$(kubectl config view --minify -o jsonpath='{.contexts[0].context.cluster}')
server=$(kubectl config view --minify -o jsonpath='{.clusters[0].cluster.server}')
ca=$(kubectl config view --minify --raw -o jsonpath='{.clusters[0].cluster.certificate-authority-data}')
token=$(kubectl -n paylink-support create token support --duration="${hours}h")

# Written whole, private from the start: the token never passes through a command line.
(umask 077
 cat > "$out.new" <<KUBECONFIG
apiVersion: v1
kind: Config
clusters:
  - name: $cluster
    cluster:
      server: $server
      certificate-authority-data: $ca
users:
  - name: support
    user:
      token: $token
contexts:
  - name: $context-support
    context: {cluster: $cluster, user: support, namespace: paylink}
current-context: $context-support
KUBECONFIG
)
mv "$out.new" "$out"
echo "Read-only kubeconfig, valid ${hours} h: $out"
