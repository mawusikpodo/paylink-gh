#!/usr/bin/env bash
# The whole of PayLink on a local k3s cluster in Docker (k3d), from the Helm charts (#125).
# docs/runbooks/local-cluster.md.
#
#   deploy/scripts/dev-secrets.sh        # once: deploy/.env and the signing key
#   ./mvnw install -DskipTests && deploy/scripts/build-images.sh   # the images, tagged local
#   deploy/scripts/k3d-up.sh             # cluster, edge, secrets, data stores, the eight apps
#   deploy/scripts/k3d-up.sh apps        # again after a rebuild: re-import images, roll the apps
#   deploy/scripts/k3d-up.sh data        # again after a change to the data chart (backups, #126)
#   deploy/scripts/k3d-up.sh edge        # again after a change to the edge (cert-manager, #127)
#   deploy/scripts/k3d-up.sh hardening   # again after a change to #130's cluster controls (namespace,
#                                        # audit policy, support RBAC, the database users' Secret)
#   k3d cluster delete paylink           # all of it, volumes included
#
# The laptop reaches the gateway at https://api.127.0.0.1.sslip.io and the login at
# https://login.127.0.0.1.sslip.io, through Traefik on 443 (plain HTTP on 8000 redirects), with
# certificates from Pebble. Clients trust them through ~/.kube/paylink-k3d-ca.pem (Pebble's root).
# account-service's internal API stays on localhost:8081, for the regression suite's setup.
# The docker compose stack is not needed (and better stopped: memory).
# kubectl: KUBECONFIG=~/.kube/paylink-k3d. Your ~/.kube/config is not touched.
#
# SECRETS=sealed: the secrets as on k3s (#128), generated and sealed by sealed-secrets.sh into
# deploy/sealed/k3d-<cluster> (not committed: a new cluster has a new key), not from deploy/.env.
# For a fresh cluster: Postgres takes its password when its volume is created. CLUSTER=<name> makes
# a second cluster beside paylink (stop paylink first: the same ports), e.g.
#   k3d cluster stop paylink; CLUSTER=sealtest SECRETS=sealed deploy/scripts/k3d-up.sh
set -euo pipefail
cd "$(dirname "$0")/../.."
eval "$(deploy/scripts/k8s-tools.sh env)"

CLUSTER=${CLUSTER:-paylink}
SECRETS=${SECRETS:-env}
CERT_MANAGER_VERSION=v1.21.3
PEBBLE_IMAGE=ghcr.io/letsencrypt/pebble:2.10.3
LOCAL_CA=${LOCAL_CA:-$HOME/.kube/$CLUSTER-k3d-ca.pem}
K3S_IMAGE=${K3S_IMAGE:-rancher/k3s:v1.37.3-k3s1}   # the same k3s as the node (bootstrap-node.sh)
export KUBECONFIG=${KUBECONFIG_K3D:-$HOME/.kube/$CLUSTER-k3d}
apps=(auth-service account-service transfer-service onboarding-service notification-service
      api-gateway momo-simulator ghipss-simulator)
helm_dir=deploy/helm
# Every chart below is installed with --force-conflicts: after Argo CD ran this cluster (#129,
# argocd.sh uninstall), its controller still owns the fields under server-side apply, and Helm 4
# would refuse them. Here, this script is the one owner.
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
      -p "127.0.0.1:443:443@loadbalancer" -p "127.0.0.1:8000:80@loadbalancer" -p "127.0.0.1:8081:30081@server:0" \
      --kubeconfig-update-default=false --kubeconfig-switch-context=false --wait
  fi
  # A cluster made before #127 lacks the HTTPS ports.
  if ! docker port "k3d-$CLUSTER-serverlb" 443 > /dev/null 2>&1; then
    log "Adding ports 443 and 8000 (Traefik)"
    k3d cluster edit "$CLUSTER" --port-add "127.0.0.1:443:443@loadbalancer" > /dev/null
    k3d cluster edit "$CLUSTER" --port-add "127.0.0.1:8000:80@loadbalancer" > /dev/null
  fi
  mkdir -p "$(dirname "$KUBECONFIG")"
  (umask 077 && k3d kubeconfig get "$CLUSTER" > "$KUBECONFIG")
  audit_log
  namespace
  kubectl apply -f deploy/cluster/support-rbac.yaml > /dev/null
}

# The namespace and its default policies. Denying egress cuts off an app whose own policy lists no
# destinations yet (a cluster from before #130): until every app's has them, that one waits.
namespace() {
  local d without=()
  for d in $(kubectl -n paylink get deploy -o name 2> /dev/null | cut -d/ -f2); do
    [[ $(kubectl -n paylink get networkpolicy "$d" -o jsonpath='{.spec.policyTypes}' 2> /dev/null) == *Egress* ]] \
      || without+=("$d")
  done
  if (( ${#without[@]} )); then
    kubectl apply -f "$helm_dir/namespace.yaml" -l 'paylink.gh/egress-deny!=true' > /dev/null
    log "Not yet denying egress: no egress rules yet for ${without[*]}. Deploy the apps, then: $0 hardening"
  else
    kubectl apply -f "$helm_dir/namespace.yaml" > /dev/null
  fi
}

# The API server's audit log (#130), as on k3s: the same policy, and k3s-config.yaml's audit
# settings as a drop-in k3s reads at start. k3d has no way to add them to a cluster it made, so they
# are copied into the server's container, which restarts once (every pod with it) when they change.
audit_log() {
  local node=k3d-$CLUSTER-server-0 dir=/etc/rancher/k3s settings
  settings=$(sed -n '/^kube-apiserver-arg:/,$p' deploy/cluster/k3s-config.yaml)
  [[ -n $settings ]] || { echo "No kube-apiserver-arg in deploy/cluster/k3s-config.yaml" >&2; exit 1; }
  if [[ $(docker exec "$node" cat "$dir/config.yaml.d/audit.yaml" 2> /dev/null) == "$settings" &&
        $(docker exec "$node" cat "$dir/audit-policy.yaml" 2> /dev/null) == "$(cat deploy/cluster/audit-policy.yaml)" ]]; then
    return 0
  fi
  log "Audit log: the policy and settings into $node, which restarts"
  docker exec "$node" mkdir -p "$dir/config.yaml.d"
  docker cp deploy/cluster/audit-policy.yaml "$node:$dir/audit-policy.yaml" > /dev/null
  printf '%s\n' "$settings" | docker exec -i "$node" sh -c "cat > $dir/config.yaml.d/audit.yaml"
  docker restart "$node" > /dev/null
  for _ in $(seq 1 60); do
    kubectl get --raw /readyz > /dev/null 2>&1 && break
    sleep 5
  done
  kubectl wait --for=condition=Ready node --all --timeout=5m > /dev/null
  docker exec "$node" test -s /var/lib/rancher/k3s/server/logs/audit.log \
    || { echo "The API server is up but writes no audit log: docker logs $node" >&2; exit 1; }
}

# The public edge (#127): cert-manager, Pebble as the local ACME CA, the issuer and the redirect.
edge() {
  log "Edge: cert-manager $CERT_MANAGER_VERSION, Pebble"
  helm upgrade --install cert-manager oci://quay.io/jetstack/charts/cert-manager --version "$CERT_MANAGER_VERSION" \
    -n cert-manager --create-namespace --set crds.enabled=true --wait --timeout 10m > /dev/null
  kubectl apply -f deploy/k3d/coredns-custom.yaml > /dev/null
  kubectl -n kube-system rollout restart deploy/coredns > /dev/null
  kubectl apply -f deploy/k3d/pebble.yaml > /dev/null
  kubectl -n cert-manager rollout status deploy/pebble --timeout=5m > /dev/null
  # cert-manager must trust Pebble's own TLS certificate: the root it ships with.
  local tmp; tmp=$(mktemp -d); trap 'rm -rf "$tmp"' RETURN
  local c; c=$(docker create "$PEBBLE_IMAGE")
  docker cp "$c:/test/certs/pebble.minica.pem" "$tmp/minica.pem" > /dev/null; docker rm "$c" > /dev/null
  helm upgrade --install --force-conflicts edge "$helm_dir/paylink-edge" -f "$helm_dir/environments/k3d/edge.yaml" \
    --set caBundle="$(base64 -w0 < "$tmp/minica.pem")" > /dev/null
  pebble_restarted
}

# Pebble keeps its state in memory. Restarted (a cluster stop and start), it no longer knows
# cert-manager's ACME account, and renewals fail. Then: a new account, new certificates.
pebble_restarted() {
  local started account
  started=$(kubectl -n cert-manager get pod -l app=pebble -o jsonpath='{.items[0].status.startTime}')
  account=$(kubectl -n cert-manager get secret pebble-account -o jsonpath='{.metadata.creationTimestamp}' 2> /dev/null || true)
  [[ -n $account && $account < $started ]] || return 0
  log "Pebble restarted: a new ACME account and new certificates"
  kubectl -n cert-manager delete secret pebble-account > /dev/null
  kubectl -n cert-manager rollout restart deploy/cert-manager > /dev/null
  kubectl -n cert-manager rollout status deploy/cert-manager --timeout=5m > /dev/null
  # The Ingresses recreate them; the old certificates are from a CA that no longer exists.
  kubectl -n paylink delete certificates.cert-manager.io --all > /dev/null
  kubectl -n paylink delete secret -l controller.cert-manager.io/fao=true --ignore-not-found > /dev/null
}

# Clients trust the apps' certificates through Pebble's root, which Pebble makes when it starts.
local_ca() {
  kubectl -n cert-manager port-forward svc/pebble 15000:15000 > /dev/null 2>&1 &
  local pf=$!
  for _ in $(seq 1 20); do curl -sk -o "$LOCAL_CA.new" https://127.0.0.1:15000/roots/0 && break; sleep 1; done
  kill "$pf" 2> /dev/null || true
  grep -q "BEGIN CERTIFICATE" "$LOCAL_CA.new" || { echo "Could not fetch Pebble's root" >&2; exit 1; }
  mv "$LOCAL_CA.new" "$LOCAL_CA"
  log "Local CA: $LOCAL_CA"
}

# The cluster's secrets, from the same local values as the jars (deploy/.env). On k3s they are
# generated for the cluster and sealed instead (#128).
secrets() {
  [[ $SECRETS == sealed ]] && { sealed_secrets; return; }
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
  # Redis's users (#147): a password each and the ACL file of their hashes. Random, made once; the
  # apps read them from the Secret, so nothing local needs them.
  if ! kubectl -n paylink get secret paylink-redis > /dev/null 2>&1; then
    (umask 077; mkdir "$tmp/redis"
     printf '%s' "$(openssl rand -hex 32)" > "$tmp/redis/gateway"
     printf '%s' "$(openssl rand -hex 32)" > "$tmp/redis/auth-service"
     deploy/redis/render-acl.sh "$tmp/redis")
    apply paylink-redis --from-file="$tmp/redis"
  fi
  # An ADMIN for the regression Job (#132), random and made once; auth-service creates it when it
  # starts. STACK=k3d regression/run.sh replaces it with its own run's.
  if ! kubectl -n paylink get secret paylink-auth-admin > /dev/null 2>&1; then
    (umask 077; printf 'username=admin-%s@paylink.test\npassword=%s\n' "$(openssl rand -hex 4)" "$(openssl rand -hex 16)" > "$tmp/admin")
    apply paylink-auth-admin --from-env-file="$tmp/admin"
  fi
  # Each service's own database login (#130): random, made once; the roles sidecar beside Postgres
  # creates the roles from it.
  if ! kubectl -n paylink get secret paylink-db-users > /dev/null 2>&1; then
    (umask 077; : > "$tmp/db-users"
     for role in auth_service account_service transfer_service onboarding_service notification_service \
                 momo_simulator ghipss_simulator; do
       printf '%s=%s\n' "$role" "$(openssl rand -hex 32)" >> "$tmp/db-users"
     done)
    apply paylink-db-users --from-env-file="$tmp/db-users"
  fi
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

# As on k3s (#128): the controller, its certificate, values generated for this cluster, sealed, applied.
sealed_secrets() {
  local env=k3d-$CLUSTER dir=deploy/sealed/k3d-$CLUSTER
  log "Secrets sealed for this cluster ($dir)"
  deploy/scripts/sealed-secrets.sh install
  if [[ -f $dir/cert.pem ]] && ! cmp -s <(kubeseal --controller-name sealed-secrets-controller \
       --controller-namespace kube-system --fetch-cert) "$dir/cert.pem"; then
    log "  $dir is from an earlier cluster of this name: starting over"
    rm -rf "$dir"
  fi
  deploy/scripts/sealed-secrets.sh cert "$env"
  # Appended: a rerun generates nothing new, and must not erase what was shown the first time.
  (umask 077; ADMIN_USERNAME=${ADMIN_USERNAME:-admin@paylink.test} deploy/scripts/sealed-secrets.sh generate "$env" \
     >> "$dir/shown-once.txt")
  log "  The ADMIN's password and the backups' keys: $dir/shown-once.txt"
  # The backups' bucket is the in-cluster store here: its keys are random too.
  if [[ ! -f $dir/paylink-backup-store.yaml ]]; then
    local store; store=$(mktemp)
    (umask 077; printf 'endpoint=http://backup-store:8080\nregion=local\nbucket=paylink-backups\naccess-key-id=%s\nsecret-access-key=%s\n' \
       "$(openssl rand -hex 12)" "$(openssl rand -hex 24)" > "$store")
    deploy/scripts/sealed-secrets.sh import "$env" paylink-backup-store "$store" 2> /dev/null
    shred -u "$store"
  fi
  deploy/scripts/sealed-secrets.sh apply "$env"
}

data() {
  log "Data stores"
  helm upgrade --install --force-conflicts data "$helm_dir/paylink-data" -n paylink \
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
    helm upgrade --install --force-conflicts "$app" "$helm_dir/paylink-app" -n paylink "${files[@]}" \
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
  all) start=$(date +%s); cluster; edge; secrets; data; images; install_apps; wait_apps; local_ca
       log "Up in $(( $(date +%s) - start )) s. Gateway https://api.127.0.0.1.sslip.io, login https://login.127.0.0.1.sslip.io" ;;
  apps) images; install_apps; wait_apps ;;
  data) secrets; data ;;
  edge) cluster; edge; local_ca ;;
  hardening) cluster; secrets ;;
  *) echo "usage: $0 [all|apps|data|edge|hardening]" >&2; exit 2 ;;
esac
