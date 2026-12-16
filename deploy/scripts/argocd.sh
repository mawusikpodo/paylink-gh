#!/usr/bin/env bash
# Argo CD: merging to main deploys (#129, ADR 006). docs/deploy.md section 5.
#
#   deploy/scripts/argocd.sh install <env>     # Argo CD, then the root Application for <env> (k3s)
#   deploy/scripts/argocd.sh status            # every Application: sync, health, what it runs
#   deploy/scripts/argocd.sh password          # the admin password, for the UI
#   deploy/scripts/argocd.sh ui                # the UI on https://localhost:8443 (port-forward)
#   deploy/scripts/argocd.sh uninstall         # Argo CD gone; everything it deployed keeps running
#
# install applies one Application by hand: "paylink", which renders deploy/argocd/apps for the
# environment from the deploy branch. That chart makes one Application per app, plus the data
# stores, the edge and the sealed secrets, all read from the same branch. CI merges main into it and
# commits the image tags (deploy-images.sh). From then on Git is the only way in: each sync is
# automated, and a change made by hand is put back.
#
# Overrides, for a rehearsal on k3d (docs/runbooks/local-cluster.md): DEPLOY_BRANCH (deploy/k3s)
# and ROOT_VALUES, a YAML file of extra values for deploy/argocd/apps (deploy/argocd/k3d-rehearsal.yaml).
set -euo pipefail
cd "$(dirname "$0")/../.."
eval "$(deploy/scripts/k8s-tools.sh env)"

ARGOCD_CHART_VERSION=10.20.12   # Argo CD v3.6.6
REPO_URL=https://github.com/mawusikpodo/paylink-gh.git
log() { echo "[$(date +%H:%M:%S)] $*" >&2; }

install() {
  local env=$1 branch=${DEPLOY_BRANCH:-deploy/k3s}
  [[ -d deploy/helm/environments/$env ]] || { echo "No environment $env" >&2; exit 2; }
  log "Argo CD (chart $ARGOCD_CHART_VERSION)"
  helm upgrade --install argocd argo-cd --repo https://argoproj.github.io/argo-helm \
    --version "$ARGOCD_CHART_VERSION" -n argocd --create-namespace -f deploy/argocd/values.yaml \
    --wait --timeout 10m > /dev/null
  log "Root Application for $env, from $branch"
  local extra=""
  [[ -n ${ROOT_VALUES:-} ]] && extra=$(sed 's/^/        /' "$ROOT_VALUES")
  kubectl apply -f - > /dev/null <<YAML
apiVersion: argoproj.io/v1alpha1
kind: Application
metadata:
  name: paylink
  namespace: argocd
spec:
  project: default
  destination: {server: https://kubernetes.default.svc, namespace: argocd}
  source:
    repoURL: $REPO_URL
    targetRevision: $branch
    path: deploy/argocd/apps
    helm:
      valuesObject:
        environment: $env
        repoURL: $REPO_URL
        deployBranch: $branch
$extra
  syncPolicy:
    automated: {prune: true, selfHeal: true}
YAML
  log "Applied. Watch it: $0 status"
}

uninstall() {
  local app
  # Without their finalizers, deleting the Applications leaves what they deployed in place.
  for app in $(kubectl -n argocd get applications.argoproj.io -o name 2> /dev/null); do
    kubectl -n argocd patch "$app" --type merge -p '{"metadata":{"finalizers":null}}' > /dev/null
  done
  kubectl -n argocd delete applications.argoproj.io --all --wait > /dev/null 2>&1 || true
  helm uninstall argocd -n argocd --wait > /dev/null 2>&1 || true
  kubectl delete namespace argocd --wait > /dev/null 2>&1 || true
  log "Argo CD removed; the apps are as it left them"
}

status() {
  kubectl -n argocd get applications.argoproj.io \
    -o custom-columns='APP:.metadata.name,SYNC:.status.sync.status,HEALTH:.status.health.status,REVISIONS:.status.sync.revisions,IMAGES:.status.summary.images'
}

case ${1:-} in
  install) [[ $# == 2 ]] || { echo "usage: $0 install <env>" >&2; exit 2; }; install "$2" ;;
  status) status ;;
  uninstall) uninstall ;;
  password) kubectl -n argocd get secret argocd-initial-admin-secret -o jsonpath='{.data.password}' | base64 -d; echo ;;
  ui) log "https://localhost:8443 (user admin, '$0 password'); Ctrl-C to stop"
      kubectl -n argocd port-forward svc/argocd-server 8443:443 ;;
  *) sed -n '2,17p' "$0" | sed 's/^# \{0,1\}//' >&2; exit 2 ;;
esac
