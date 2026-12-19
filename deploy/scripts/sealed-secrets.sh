#!/usr/bin/env bash
# The cluster's secrets, generated for it and sealed into Git (#128). docs/runbooks/secrets.md.
#
#   deploy/scripts/sealed-secrets.sh install                    # the controller, in kube-system
#   deploy/scripts/sealed-secrets.sh cert <env>                 # its public certificate, into Git
#   deploy/scripts/sealed-secrets.sh generate <env>             # every Secret not sealed yet, fresh
#   deploy/scripts/sealed-secrets.sh import <env> <secret> <file>   # values from outside (KEY=value)
#   deploy/scripts/sealed-secrets.sh apply <env>                # the sealed files, into the cluster
#   deploy/scripts/sealed-secrets.sh rotate <env> <secret>      # new values for one Secret, applied
#   deploy/scripts/sealed-secrets.sh backup-key <file>          # the controller's private key
#
# <env> is a directory under deploy/sealed/ (k3s). Sealed files are encrypted with the cluster's
# public certificate, so they can be public: only that cluster's controller can open them. Values
# are random and made here, never copied from deploy/.env, and pass only through files in a
# private temporary directory. The two a person needs (the ADMIN's password, the backups'
# passphrase) are shown once.
#
# KUBECONFIG must name the cluster: `cert`, `apply` and `rotate` check its certificate is the one
# in deploy/sealed/<env>/cert.pem, so one cluster's secrets never go to another.
set -euo pipefail
cd "$(dirname "$0")/../.."
eval "$(deploy/scripts/k8s-tools.sh env)"

CHART_VERSION=2.22.0     # controller 0.41.2, as kubeseal (k8s-tools.sh)
CONTROLLER=sealed-secrets-controller
NS=paylink
SEALED_ROOT=${SEALED_ROOT:-deploy/sealed}
log() { echo "[$(date +%H:%M:%S)] $*" >&2; }
die() { echo "$*" >&2; exit 1; }

# Every Secret the charts reference, and what uses it: those pods restart on rotation.
declare -A USERS=(
  [paylink-db]="postgres (the backup CronJob)"
  [paylink-db-users]="account-service transfer-service auth-service onboarding-service notification-service momo-simulator ghipss-simulator"
  [paylink-auth-clients]="auth-service transfer-service onboarding-service notification-service"
  [paylink-auth-signing-key]="auth-service"
  [paylink-auth-admin]="auth-service"
  [paylink-momo-webhook]="transfer-service momo-simulator"
  [paylink-onboarding-otp]="onboarding-service"
  [paylink-redis]="redis api-gateway auth-service"
  [paylink-backup-crypt]="(the backup CronJob)"
  [paylink-backup-store]="(the backup CronJob)"
  [paylink-regression-github]="(the regression Job)"
)
GENERATED=(paylink-db paylink-db-users paylink-auth-clients paylink-auth-signing-key paylink-auth-admin paylink-momo-webhook
           paylink-onboarding-otp paylink-backup-crypt paylink-redis)

work=$(mktemp -d); chmod 700 "$work"
trap 'find "$work" -type f -exec shred -u {} + 2>/dev/null; rm -rf "$work"' EXIT
hex() { openssl rand -hex "$1"; }

dir_of() {
  [[ $1 =~ ^[a-z0-9-]+$ ]] || die "Bad environment name '$1'"
  echo "$SEALED_ROOT/$1"
}

cluster_cert() { kubeseal --controller-name "$CONTROLLER" --controller-namespace kube-system --fetch-cert; }

# The cluster behind KUBECONFIG must be the one this environment's files were sealed for.
same_cluster() {
  local dir; dir=$(dir_of "$1")
  [[ -f $dir/cert.pem ]] || die "No $dir/cert.pem: run '$0 cert $1' first"
  cmp -s <(cluster_cert) "$dir/cert.pem" \
    || die "The cluster behind KUBECONFIG (${KUBECONFIG:-~/.kube/config}) is not the one $dir was sealed for"
}

# values <secret>: writes the Secret's fresh values to $work/<secret>, as KEY=value lines (or files).
values() {
  local s=$1 f=$work/$1
  (umask 077
  case $s in
    paylink-db) printf 'username=paylink\npassword=%s\n' "$(hex 32)" > "$f" ;;
    paylink-db-users)
      # A login per service, for its own database only (#130); the roles sidecar beside Postgres
      # creates them. Keys are the role names (paylink-data's postgres.serviceRoles).
      local role; : > "$f"
      for role in auth_service account_service transfer_service onboarding_service notification_service \
                  momo_simulator ghipss_simulator; do
        printf '%s=%s\n' "$role" "$(hex 32)" >> "$f"
      done ;;
    paylink-auth-clients)
      printf 'transfer-service=%s\nonboarding-service=%s\nnotification-service=%s\ndemo-partner=%s\n' \
        "$(hex 32)" "$(hex 32)" "$(hex 32)" "$(hex 32)" > "$f" ;;
    paylink-auth-signing-key)
      mkdir "$f.d"; openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$f.d/auth-signing-key.pem" 2> /dev/null ;;
    paylink-auth-admin)
      [[ -n ${ADMIN_USERNAME:-} ]] || die "Set ADMIN_USERNAME (the ADMIN's login, an e-mail address) for paylink-auth-admin"
      printf 'username=%s\npassword=%s\n' "$ADMIN_USERNAME" "$(hex 16)" > "$f" ;;
    paylink-momo-webhook) printf 'secret=%s\n' "$(hex 32)" > "$f" ;;
    paylink-onboarding-otp) printf 'key=%s\n' "$(hex 32)" > "$f" ;;
    paylink-redis)
      # A password per Redis user, and the ACL file Redis loads, which holds only their hashes (#147).
      mkdir "$f.d"; printf '%s' "$(hex 32)" > "$f.d/gateway"; printf '%s' "$(hex 32)" > "$f.d/auth-service"
      deploy/redis/render-acl.sh "$f.d" ;;
    paylink-backup-crypt) printf 'passphrase=%s\nsalt=%s\n' "$(hex 32)" "$(hex 32)" > "$f" ;;
    paylink-regression-github) die "paylink-regression-github holds a token from GitHub: '$0 import <env> paylink-regression-github <file>' (docs/runbooks/regression.md)" ;;
    paylink-backup-store) die "paylink-backup-store holds the bucket's keys from Oracle: '$0 import <env> paylink-backup-store <file>' (docs/deploy.md 2.2)" ;;
    *) die "Unknown secret $s. Known: ${!USERS[*]}" ;;
  esac)
}

# seal <env> <secret>: seals $work/<secret> into deploy/sealed/<env>/<secret>.yaml.
seal() {
  local dir src=$work/$2; dir=$(dir_of "$1")
  local from=(--from-env-file="$src"); [[ -d $src.d ]] && from=(--from-file="$src.d")
  kubectl create secret generic "$2" -n "$NS" "${from[@]}" --dry-run=client -o yaml \
    | kubeseal --cert "$dir/cert.pem" --format yaml > "$dir/$2.yaml.new"
  mv "$dir/$2.yaml.new" "$dir/$2.yaml"
  log "Sealed $dir/$2.yaml"
}

# Values a person must keep, shown once.
show_once() {
  case $1 in
    paylink-auth-admin)
      echo; echo "The ADMIN's login, shown once. Keep it in your password manager:"; cat "$work/$1"; echo ;;
    paylink-backup-crypt)
      echo; echo "The backups' encryption keys, shown once. Keep them in your password manager, outside the"
      echo "cluster: without them no backup can be read (docs/runbooks/restore.md):"; cat "$work/$1"; echo ;;
  esac
}

# The Secret as the controller wrote it, once it has the sealed file's values (by resourceVersion).
wait_unsealed() {
  local s=$1 before=$2
  for _ in $(seq 1 60); do
    local now; now=$(kubectl -n "$NS" get secret "$s" -o jsonpath='{.metadata.resourceVersion}' 2> /dev/null || true)
    [[ -n $now && $now != "$before" ]] && return 0
    sleep 1
  done
  kubectl -n "$NS" get sealedsecret "$s" -o jsonpath='{.status.conditions[0].message}{"\n"}' >&2 || true
  die "The controller did not unseal $s"
}

# All at once, then wait for each. Safe since #149: the pools are sized so that every app restarting
# together fits Postgres's connections (helm-check.sh checks it). Before, all seven at once passed
# the limit ("too many clients"), and #128 restarted them one by one.
restart_users() {
  local d deploys=()
  # Redis reads its users only when it starts: it goes first, then the apps with the new passwords.
  # In between, the gateway's limits are off (it fails open) and logins get 503: seconds.
  if [[ " ${USERS[$1]} " == *" redis "* ]]; then
    kubectl -n "$NS" rollout restart statefulset/redis > /dev/null
    kubectl -n "$NS" rollout status statefulset/redis --timeout=5m > /dev/null
    log "  redis restarted"
  fi
  for d in ${USERS[$1]}; do
    [[ $d == "(the"* || $d == postgres || $d == redis ]] && continue
    kubectl -n "$NS" get deploy "$d" > /dev/null 2>&1 && deploys+=("$d")
  done
  for d in "${deploys[@]}"; do kubectl -n "$NS" rollout restart "deploy/$d" > /dev/null; done
  for d in "${deploys[@]}"; do
    kubectl -n "$NS" rollout status "deploy/$d" --timeout=5m > /dev/null
    log "  $d restarted"
  done
}

cmd=${1:-}; shift || true
case $cmd in
  install)
    log "Sealed Secrets controller (chart $CHART_VERSION) in kube-system"
    # keyrenewperiod 0: one sealing key, backed up once. A renewed key would add a key, keep the old
    # ones and need a new backup; real rotation is re-sealing the values (rotate).
    helm upgrade --install sealed-secrets sealed-secrets --repo https://bitnami.github.io/sealed-secrets \
      --version "$CHART_VERSION" -n kube-system --set-string fullnameOverride="$CONTROLLER" \
      --set-string keyrenewperiod=0 --wait --timeout 10m > /dev/null
    kubectl -n kube-system rollout status "deploy/$CONTROLLER" --timeout=5m > /dev/null
    log "Done. Next: '$0 backup-key <file>', then '$0 cert <env>'" ;;

  cert)
    [[ $# == 1 ]] || die "usage: $0 cert <env>"
    dir=$(dir_of "$1"); mkdir -p "$dir"
    cluster_cert > "$work/cert.pem"
    if [[ -f $dir/cert.pem ]] && ! cmp -s "$work/cert.pem" "$dir/cert.pem"; then
      die "$dir/cert.pem is another cluster's (or an older key's). Its sealed files open only there. Move the directory away to start over."
    fi
    cp "$work/cert.pem" "$dir/cert.pem"
    openssl x509 -in "$dir/cert.pem" -noout -subject -enddate >&2
    log "Wrote $dir/cert.pem (public)" ;;

  generate)
    [[ $# == 1 ]] || die "usage: $0 generate <env>"
    dir=$(dir_of "$1"); [[ -f $dir/cert.pem ]] || die "No $dir/cert.pem: run '$0 cert $1' first"
    for s in "${GENERATED[@]}"; do
      if [[ -f $dir/$s.yaml ]]; then log "Kept $dir/$s.yaml"; continue; fi
      values "$s"; seal "$1" "$s"; show_once "$s"
    done
    [[ -f $dir/paylink-backup-store.yaml ]] || log "Not yet: paylink-backup-store, from Oracle (docs/deploy.md 2.2)"
    log "Commit $dir, then '$0 apply $1'" ;;

  import)
    [[ $# == 3 ]] || die "usage: $0 import <env> <secret> <file of KEY=value lines>"
    dir=$(dir_of "$1"); [[ -f $dir/cert.pem ]] || die "No $dir/cert.pem: run '$0 cert $1' first"
    [[ -n ${USERS[$2]:-} ]] || die "Unknown secret $2. Known: ${!USERS[*]}"
    [[ -f $3 ]] || die "No file $3"
    (umask 077; cp "$3" "$work/$2")
    seal "$1" "$2"
    log "Sealed. Delete $3 now (shred -u), then commit $dir/$2.yaml" ;;

  apply)
    [[ $# == 1 ]] || die "usage: $0 apply <env>"
    same_cluster "$1"; dir=$(dir_of "$1")
    kubectl get namespace "$NS" > /dev/null
    kubectl apply -f "$dir" > /dev/null
    # Unsealed means the controller reports this generation of the file as synced, not merely that
    # a Secret exists: a changed file leaves the old Secret in place until it is opened.
    for f in "$dir"/*.yaml; do
      s=$(basename "$f" .yaml) state=
      for _ in $(seq 1 30); do
        state=$(kubectl -n "$NS" get sealedsecret "$s" \
          -o jsonpath='{.metadata.generation}/{.status.observedGeneration}/{.status.conditions[?(@.type=="Synced")].status}')
        [[ $state =~ ^([0-9]+)/([0-9]+)/True$ && ${BASH_REMATCH[1]} == "${BASH_REMATCH[2]}" ]] && break
        sleep 1
      done
      [[ $state == */True ]] \
        || die "$s not unsealed: $(kubectl -n "$NS" get sealedsecret "$s" -o jsonpath='{.status.conditions[0].message}')"
      log "  $s"
    done ;;

  rotate)
    [[ $# == 2 ]] || die "usage: $0 rotate <env> <secret>"
    env=$1 s=$2; dir=$(dir_of "$env")
    [[ -f $dir/$s.yaml ]] || die "No $dir/$s.yaml: nothing sealed to rotate"
    case $s in
      paylink-backup-crypt) die "Not rotated: the existing backups were encrypted with it. See docs/runbooks/secrets.md" ;;
      paylink-auth-admin) die "Not rotated: the ADMIN already exists, so a new password here would change nothing. See docs/runbooks/secrets.md" ;;
      paylink-backup-store) die "Make a new key in Oracle's console, then: $0 import $env $s <file>, $0 apply $env" ;;
      paylink-regression-github) die "Make a new token on GitHub, then: $0 import $env $s <file>, $0 apply $env" ;;
    esac
    same_cluster "$env"
    values "$s"
    before=$(kubectl -n "$NS" get secret "$s" -o jsonpath='{.metadata.resourceVersion}')
    seal "$env" "$s"
    kubectl apply -f "$dir/$s.yaml" > /dev/null
    wait_unsealed "$s" "$before"
    log "Unsealed in the cluster"
    if [[ $s == paylink-db ]]; then
      # Postgres keeps its password in its data, not the Secret. Open sessions carry on; new ones
      # need the new password, which the apps have once restarted, just below. The password goes in
      # on stdin, never on a command line; it is hex, so it needs no quoting.
      sed -n 's/^password=//p' "$work/$s" \
        | kubectl -n "$NS" exec -i postgres-0 -- sh -c \
            'read -r p; printf "ALTER USER \"%s\" PASSWORD '"'"'%s'"'"';\n" "$POSTGRES_USER" "$p" | psql -v ON_ERROR_STOP=1 -q -U "$POSTGRES_USER" -d postgres'
      log "Postgres has the new password"
    fi
    if [[ $s == paylink-db-users ]]; then
      # The roles sidecar sets them once it sees the Secret's new files (the kubelet refreshes them
      # within about a minute): only then may the apps restart with them.
      since=$(date -u +%Y-%m-%dT%H:%M:%SZ)
      for _ in $(seq 1 60); do
        kubectl -n "$NS" logs postgres-0 -c roles --since-time="$since" | grep -q "Roles and passwords in place" && break
        sleep 5
      done
      kubectl -n "$NS" logs postgres-0 -c roles --since-time="$since" | grep -q "Roles and passwords in place" \
        || die "Postgres's roles sidecar did not apply the new passwords in 5 minutes: kubectl -n $NS logs postgres-0 -c roles"
      log "Postgres has the new passwords"
    fi
    restart_users "$s"
    log "Rotated $s. Commit $dir/$s.yaml now: the cluster and Git must agree" ;;

  backup-key)
    [[ $# == 1 ]] || die "usage: $0 backup-key <file>"
    [[ ! -e $1 ]] || die "$1 exists"
    (umask 077; kubectl -n kube-system get secret -l sealedsecrets.bitnami.com/sealed-secrets-key -o yaml > "$1")
    n=$(grep -c "^- apiVersion" "$1" || true)
    log "Wrote $n key(s) to $1. Store it outside the cluster (password manager), then shred -u $1" ;;

  *) sed -n '2,10p' "$0" | sed 's/^# \{0,1\}//' >&2; exit 2 ;;
esac
