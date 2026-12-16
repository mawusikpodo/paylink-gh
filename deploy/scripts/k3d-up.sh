#!/usr/bin/env bash
# The whole of PayLink on a local k3s cluster in Docker (k3d), from the Helm charts (#125).
# docs/runbooks/local-cluster.md.
#
#   deploy/scripts/dev-secrets.sh        # once: deploy/.env and the signing key
#   ./mvnw install -DskipTests && deploy/scripts/build-images.sh   # the images, tagged local
#   deploy/scripts/k3d-up.sh             # cluster, secrets, data stores, the eight apps
#   deploy/scripts/k3d-up.sh apps        # again after a rebuild: re-import images, roll the apps
#   deploy/scripts/k3d-up.sh data        # again after a change to the data chart (backups, #126)
#   k3d cluster delete paylink           # all of it, volumes included
#
# The laptop reaches the gateway on localhost:8080, auth-service on localhost:9000 and
# account-service on localhost:8081, as with the jars. So the jars and the cluster can't run at the
# same time, and the docker compose stack is not needed (and better stopped: memory).
# kubectl: KUBECONFIG=~/.kube/paylink-k3d. Your ~/.kube/config is not touched.
set -euo pipefail
cd "$(dirname "$0")/../.."
eval "$(deploy/scripts/k8s-tools.sh env)"

CLUSTER=paylink
K3S_IMAGE=${K3S_IMAGE:-rancher/k3s:v1.37.3-k3s1}   # the same k3s as the node (bootstrap-node.sh)
export KUBECONFIG=${KUBECONFIG_K3D:-$HOME/.kube/paylink-k3d}
apps=(auth-service account-service transfer-service onboarding-service notification-service
      api-gateway momo-simulator ghipss-simulator)
helm_dir=deploy/helm
log() { echo "[$(date +%H:%M:%S)] $*"; }

[[ -f deploy/.env && -f deploy/secrets/auth-signing-key.pem ]] \
  || { echo "Run deploy/scripts/dev-secrets.sh first" >&2; exit 2; }
for app in "${apps[@]}"; do
  docker image inspect "paylink-$app:local" > /dev/null 2>&1 \
    || { echo "No image paylink-$app:local: ./mvnw install -DskipTests && deploy/scripts/build-images.sh" >&2; exit 2; }
done

cluster() {
  if k3d cluster list "$CLUSTER" > /dev/null 2>&1; then
    log "Cluster $CLUSTER exists"
  else
    log "Creating cluster $CLUSTER ($K3S_IMAGE)"
    # Ports on 127.0.0.1 only. The kubeconfig goes to its own file, not ~/.kube/config.
    k3d cluster create "$CLUSTER" --image "$K3S_IMAGE" --servers 1 --agents 0 \
      --api-port 127.0.0.1:6550 \
      -p "127.0.0.1:8080:30080@server:0" -p "127.0.0.1:9000:30900@server:0" -p "127.0.0.1:8081:30081@server:0" \
      --kubeconfig-update-default=false --kubeconfig-switch-context=false --wait
  fi
  mkdir -p "$(dirname "$KUBECONFIG")"
  (umask 077 && k3d kubeconfig get "$CLUSTER" > "$KUBECONFIG")
  kubectl apply -f "$helm_dir/namespace.yaml" > /dev/null
}

# The cluster's secrets, from the same local values as the jars (deploy/.env). On k3s they are
# generated for the cluster and sealed instead (#128).
secrets() {
  log "Secrets from deploy/.env"
  local tmp; tmp=$(mktemp -d); trap 'rm -rf "$tmp"' RETURN
  ( set -a; . deploy/.env; set +a; umask 077
    printf 'username=%s\npassword=%s\n' "${POSTGRES_USER:-paylink}" "${POSTGRES_PASSWORD:-paylink-dev}" > "$tmp/db"
    printf 'transfer-service=%s\nonboarding-service=%s\nnotification-service=%s\ndemo-partner=%s\n' \
      "$TRANSFER_SERVICE_CLIENT_SECRET" "$ONBOARDING_SERVICE_CLIENT_SECRET" \
      "$NOTIFICATION_SERVICE_CLIENT_SECRET" "${DEMO_PARTNER_CLIENT_SECRET:-}" > "$tmp/clients"
    printf 'secret=%s\n' "$MOMO_WEBHOOK_SECRET" > "$tmp/momo"
    printf 'key=%s\n' "$ONBOARDING_OTP_KEY" > "$tmp/otp" )
  apply() { kubectl -n paylink create secret generic "$@" --dry-run=client -o yaml | kubectl apply -f - > /dev/null; }
  apply paylink-db --from-env-file="$tmp/db"
  apply paylink-auth-clients --from-env-file="$tmp/clients"
  apply paylink-momo-webhook --from-env-file="$tmp/momo"
  apply paylink-onboarding-otp --from-env-file="$tmp/otp"
  apply paylink-auth-signing-key --from-file=auth-signing-key.pem=deploy/secrets/auth-signing-key.pem
  # The backups' bucket (the in-cluster store) and their encryption keys (#126): random, and made
  # once. A new passphrase would leave the existing backups unreadable.
  if ! kubectl -n paylink get secret paylink-backup-crypt > /dev/null 2>&1; then
    (umask 077
     printf 'endpoint=http://backup-store:8080\nregion=local\nbucket=paylink-backups\naccess-key-id=%s\nsecret-access-key=%s\n' \
       "$(openssl rand -hex 12)" "$(openssl rand -hex 24)" > "$tmp/store"
     printf 'passphrase=%s\nsalt=%s\n' "$(openssl rand -hex 32)" "$(openssl rand -hex 32)" > "$tmp/crypt")
    apply paylink-backup-store --from-env-file="$tmp/store"
    apply paylink-backup-crypt --from-env-file="$tmp/crypt"
  fi
}

data() {
  log "Data stores"
  helm upgrade --install data "$helm_dir/paylink-data" -n paylink \
    -f "$helm_dir/environments/k3d/data.yaml" --wait --timeout 10m > /dev/null
}

images() {
  log "Importing the eight images"
  local refs=()
  for app in "${apps[@]}"; do refs+=("paylink-$app:local"); done
  k3d image import -c "$CLUSTER" "${refs[@]}" > /dev/null
}

install_apps() {
  # A connection to a NodePort reaches the network policy with its original source: k3d's load
  # balancer, on k3d's Docker network. Its range differs per machine, so it is read here, and
  # allowed only into the apps the laptop reaches (those with a nodePort).
  local docker_net
  docker_net=$(docker network inspect "k3d-$CLUSTER" -f '{{(index .IPAM.Config 0).Subnet}}')
  for app in "${apps[@]}"; do
    files=(-f "$helm_dir/values/$app.yaml" -f "$helm_dir/environments/k3d/common.yaml")
    if [[ -f $helm_dir/environments/k3d/$app.yaml ]]; then
      files+=(-f "$helm_dir/environments/k3d/$app.yaml")
      grep -q nodePort "$helm_dir/environments/k3d/$app.yaml" \
        && files+=(--set "networkPolicy.allowCidrs={10.42.0.1/32,$docker_net}")
    fi
    # A rebuilt image keeps the tag "local": its ID, as an annotation, is what makes the pods roll.
    helm upgrade --install "$app" "$helm_dir/paylink-app" -n paylink "${files[@]}" \
      --set-string podAnnotations.paylink\\.gh/image-id="$(docker image inspect -f '{{.Id}}' "paylink-$app:local")" > /dev/null
    log "  $app"
  done
}

wait_apps() {
  log "Waiting for the apps to be ready"
  for app in "${apps[@]}"; do
    kubectl -n paylink rollout status "deploy/$app" --timeout=10m > /dev/null
  done
  kubectl -n paylink get pods -o wide
}

case ${1:-all} in
  all) start=$(date +%s); cluster; secrets; data; images; install_apps; wait_apps
       log "Up in $(( $(date +%s) - start )) s. Gateway http://localhost:8080, auth http://localhost:9000" ;;
  apps) images; install_apps; wait_apps ;;
  data) secrets; data ;;
  *) echo "usage: $0 [all|apps|data]" >&2; exit 2 ;;
esac
