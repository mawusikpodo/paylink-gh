#!/usr/bin/env bash
# kubectl access to PayLink's k3s node through SSH (#124). The API server (6443) is not reachable
# from the internet; a local forward carries kubectl's traffic over SSH instead.
#
#   deploy/scripts/k3s-kubeconfig.sh fetch ubuntu@<host>    # once: ~/.kube/paylink-k3s
#   deploy/scripts/k3s-kubeconfig.sh tunnel ubuntu@<host>   # leave running while you use kubectl
#   KUBECONFIG=~/.kube/paylink-k3s kubectl get nodes
#
# The kubeconfig holds the cluster's admin credentials: it stays in ~/.kube (mode 600), never in
# the repo. LOCAL_PORT (default 16443) is the laptop end of the tunnel; SSH_OPTS is passed to ssh
# (e.g. SSH_OPTS="-p 2222 -i ~/.ssh/oracle").
set -euo pipefail
cmd=${1:-}; host=${2:-}
[[ ($cmd == fetch || $cmd == tunnel) && -n $host ]] || { echo "usage: $0 fetch|tunnel <user>@<host>" >&2; exit 2; }
LOCAL_PORT=${LOCAL_PORT:-16443}
read -ra ssh_opts <<< "${SSH_OPTS:-}"
out=${KUBECONFIG_OUT:-$HOME/.kube/paylink-k3s}

case $cmd in
  fetch)
    mkdir -p "$(dirname "$out")"
    umask 077
    # k3s writes it for root only (write-kubeconfig-mode 0600).
    ssh "${ssh_opts[@]}" "$host" sudo cat /etc/rancher/k3s/k3s.yaml \
      | sed -e "s#https://127.0.0.1:6443#https://127.0.0.1:$LOCAL_PORT#" \
            -e 's/\bdefault\b/paylink-k3s/g' > "$out"
    chmod 600 "$out"
    echo "Wrote $out (context paylink-k3s). Start the tunnel, then: KUBECONFIG=$out kubectl get nodes"
    ;;
  tunnel)
    echo "Tunnel 127.0.0.1:$LOCAL_PORT -> $host's API server; Ctrl-C to close"
    exec ssh "${ssh_opts[@]}" -N -o ExitOnForwardFailure=yes -o ServerAliveInterval=30 -L "127.0.0.1:$LOCAL_PORT:127.0.0.1:6443" "$host"
    ;;
esac
