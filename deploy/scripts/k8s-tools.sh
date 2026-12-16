#!/usr/bin/env bash
# Pinned Kubernetes tools for PayLink (#125), fetched once into ~/.cache/paylink-tools and checked
# against each project's published SHA-256. Nothing is installed system-wide.
#
#   deploy/scripts/k8s-tools.sh helm            # prints the path to helm, fetching it if needed
#   eval "$(deploy/scripts/k8s-tools.sh env)"   # puts them all first on PATH, in this shell only
#
# Tools: k3d, helm, kubectl, kubeconform, kubeseal (#128). The kubectl matches k3s's minor version. (A kubectl
# that is a link to minikube ignores KUBECONFIG; this one does not.)
set -euo pipefail

K3D_VERSION=5.9.0
HELM_VERSION=4.3.3
KUBECTL_VERSION=1.37.4
KUBECONFORM_VERSION=0.8.0
KUBESEAL_VERSION=0.41.2

tools=${PAYLINK_TOOLS_DIR:-$HOME/.cache/paylink-tools}
case $(uname -m) in aarch64|arm64) arch=arm64 ;; x86_64|amd64) arch=amd64 ;; *) echo "Unsupported $(uname -m)" >&2; exit 2 ;; esac

# get <url> <file>: downloads quietly, with retries.
get() { curl -fsSL --retry 3 -o "$2" "$1"; }
# check <file> <expected sha256>
check() {
  [[ $(sha256sum "$1" | cut -d' ' -f1) == "$2" ]] || { echo "Checksum mismatch for $1" >&2; rm -f "$1"; exit 1; }
}

tool() {
  local name=$1 dir bin
  case $name in
    k3d) dir=$tools/k3d-$K3D_VERSION ;;
    helm) dir=$tools/helm-$HELM_VERSION ;;
    kubectl) dir=$tools/kubectl-$KUBECTL_VERSION ;;
    kubeconform) dir=$tools/kubeconform-$KUBECONFORM_VERSION ;;
    kubeseal) dir=$tools/kubeseal-$KUBESEAL_VERSION ;;
    *) echo "Unknown tool $name (k3d, helm, kubectl, kubeconform, kubeseal)" >&2; exit 2 ;;
  esac
  bin=$dir/$name
  if [[ ! -x $bin ]]; then
    mkdir -p "$dir"
    local base sum
    case $name in
      k3d)
        base=https://github.com/k3d-io/k3d/releases/download/v$K3D_VERSION
        get "$base/k3d-linux-$arch" "$bin.download"
        sum=$(curl -fsSL --retry 3 "$base/checksums.txt" | awk -v f="_dist/k3d-linux-$arch" '$2==f{print $1}')
        check "$bin.download" "$sum"; mv "$bin.download" "$bin" ;;
      helm)
        base=https://get.helm.sh/helm-v$HELM_VERSION-linux-$arch.tar.gz
        get "$base" "$dir/helm.tgz"
        check "$dir/helm.tgz" "$(curl -fsSL --retry 3 "$base.sha256sum" | cut -d' ' -f1)"
        tar -xzf "$dir/helm.tgz" -C "$dir" --strip-components 1 "linux-$arch/helm"; rm "$dir/helm.tgz" ;;
      kubectl)
        base=https://dl.k8s.io/release/v$KUBECTL_VERSION/bin/linux/$arch/kubectl
        get "$base" "$bin.download"
        check "$bin.download" "$(curl -fsSL --retry 3 "$base.sha256")"; mv "$bin.download" "$bin" ;;
      kubeconform)
        base=https://github.com/yannh/kubeconform/releases/download/v$KUBECONFORM_VERSION
        get "$base/kubeconform-linux-$arch.tar.gz" "$dir/kc.tgz"
        sum=$(curl -fsSL --retry 3 "$base/CHECKSUMS" | awk -v f="kubeconform-linux-$arch.tar.gz" '$2==f{print $1}')
        check "$dir/kc.tgz" "$sum"
        tar -xzf "$dir/kc.tgz" -C "$dir" kubeconform; rm "$dir/kc.tgz" ;;
      kubeseal)
        base=https://github.com/bitnami-labs/sealed-secrets/releases/download/v$KUBESEAL_VERSION
        local file=kubeseal-$KUBESEAL_VERSION-linux-$arch.tar.gz
        get "$base/$file" "$dir/ks.tgz"
        sum=$(curl -fsSL --retry 3 "$base/sealed-secrets_${KUBESEAL_VERSION}_checksums.txt" | awk -v f="$file" '$2==f{print $1}')
        check "$dir/ks.tgz" "$sum"
        tar -xzf "$dir/ks.tgz" -C "$dir" kubeseal; rm "$dir/ks.tgz" ;;
    esac
    chmod +x "$bin"
  fi
  echo "$bin"
}

case ${1:-} in
  env)
    path=
    for t in k3d helm kubectl kubeconform kubeseal; do path+="$(dirname "$(tool "$t")"):"; done
    echo "export PATH=\"$path\$PATH\"" ;;
  k3d|helm|kubectl|kubeconform|kubeseal) tool "$1" ;;
  *) echo "usage: $0 env|k3d|helm|kubectl|kubeconform|kubeseal" >&2; exit 2 ;;
esac
