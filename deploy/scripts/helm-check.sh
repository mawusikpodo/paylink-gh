#!/usr/bin/env bash
# Checks PayLink's Helm charts (#125): helm lint, then every app rendered for every environment and
# validated against Kubernetes' schemas (kubeconform, strict). CI runs it; so can you.
#
#   deploy/scripts/helm-check.sh            # writes the rendered manifests to target/helm/<env>/
set -euo pipefail
cd "$(dirname "$0")/../.."
eval "$(deploy/scripts/k8s-tools.sh env)"
K8S_VERSION=${K8S_VERSION:-1.37.0}   # k3s v1.37
CRDS_CATALOG=c8d113b36f975e6aa942b34a80a2074d242dea08   # datreeio/CRDs-catalog, 2026-12-16
helm_dir=deploy/helm
out=target/helm
apps=(api-gateway auth-service account-service transfer-service onboarding-service
      notification-service momo-simulator ghipss-simulator)
rm -rf "$out"

# The data chart carries a copy of compose's init script: they must not drift apart.
cmp -s deploy/postgres/init-databases.sql "$helm_dir/paylink-data/files/init-databases.sql" \
  || { echo "::error::deploy/helm/paylink-data/files/init-databases.sql differs from deploy/postgres/init-databases.sql" >&2; exit 1; }

# The regression Job (#132) carries a copy of the suite: it must be regression/'s.
for f in paylink.postman_collection.json selfie.jpg; do
  cmp -s "regression/$f" "$helm_dir/paylink-regression/files/$f" \
    || { echo "::error::deploy/helm/paylink-regression/files/$f differs from regression/$f: copy it" >&2; exit 1; }
done

helm lint --strict "$helm_dir/paylink-app" -f "$helm_dir/values/api-gateway.yaml" --set image.tag=check
helm lint --strict "$helm_dir/paylink-data"
helm lint --strict "$helm_dir/paylink-edge"
helm lint --strict "$helm_dir/paylink-regression" --set environment=check,domain=check.invalid
helm lint --strict deploy/argocd/apps

# Postgres connections (#149): every pod of every app with a database holds a pool, and during a
# rollout an old and a new pod both do. So each app may need maxSize x (its most pods + 1), and all
# of them together, plus a reserve, must fit max_connections. Read from what was rendered.
CONNECTION_RESERVE=10   # the backup job (2), a restore drill (2), an operator's psql (2), sampling (1), slack
connection_budget() {
  local dir=$1 max total=0 app file pool pods need
  max=$(grep -oE 'max_connections=[0-9]+' "$dir/paylink-data.yaml" | cut -d= -f2)
  [[ -n $max ]] || { echo "No max_connections in paylink-data" >&2; exit 1; }
  printf '  %-22s %5s %5s %6s\n' app pool pods "needs"
  for app in "${apps[@]}"; do
    file=$dir/$app.yaml
    grep -q 'name: paylink-db-users$' "$file" || continue     # no database
    pool=$(sed -nE 's/^ *SPRING_DATASOURCE_HIKARI_MAXIMUMPOOLSIZE: "([0-9]+)"/\1/p' "$file")
    [[ -n $pool ]] || { echo "$app has a database but no dbPool: Hikari would take 10. Set dbPool in values/$app.yaml" >&2; exit 1; }
    pods=$(sed -nE 's/^ *maxReplicas: ([0-9]+)/\1/p' "$file")
    [[ -n $pods ]] || pods=$(sed -nE 's/^ *replicas: ([0-9]+)/\1/p' "$file")
    need=$(( pool * (pods + 1) )); total=$(( total + need ))
    printf '  %-22s %5d %5d %6d\n' "$app" "$pool" "$pods" "$need"
  done
  echo "  Postgres connections: $total for the apps, rolling, + $CONNECTION_RESERVE reserve = $(( total + CONNECTION_RESERVE )) of $max"
  (( total + CONNECTION_RESERVE <= max )) || { echo "Over Postgres's max_connections: shrink a dbPool or raise postgres.maxConnections" >&2; exit 1; }
}

for env in k3d k3s; do
  dir=$out/$env
  mkdir -p "$dir"
  cp "$helm_dir/namespace.yaml" "$dir/namespace.yaml"
  cp deploy/cluster/support-rbac.yaml "$dir/support-rbac.yaml"
  helm template data "$helm_dir/paylink-data" -n paylink -f "$helm_dir/environments/$env/data.yaml" > "$dir/paylink-data.yaml"
  helm template edge "$helm_dir/paylink-edge" -f "$helm_dir/environments/$env/edge.yaml" > "$dir/paylink-edge.yaml"
  # The regression Job's public names must be the apps'.
  [[ $(sed -nE 's/^domain: *([^ #]+).*/\1/p' "$helm_dir/environments/$env/regression.yaml") == \
     $(sed -nE 's/^domain: *([^ #]+).*/\1/p' "$helm_dir/environments/$env/common.yaml") ]] \
    || { echo "::error::domain differs between environments/$env/regression.yaml and common.yaml" >&2; exit 1; }
  helm template regression "$helm_dir/paylink-regression" -n paylink -f "$helm_dir/environments/$env/regression.yaml" \
    --set sourceCommit=check --set "imageTags.api-gateway=check" > "$dir/paylink-regression.yaml"
  for app in "${apps[@]}"; do
    files=(-f "$helm_dir/values/$app.yaml" -f "$helm_dir/environments/$env/common.yaml")
    [[ -f $helm_dir/environments/$env/$app.yaml ]] && files+=(-f "$helm_dir/environments/$env/$app.yaml")
    # The tags come from the deploy branch's images.yaml (#129); any tag renders the same objects.
    helm template "$app" "$helm_dir/paylink-app" -n paylink "${files[@]}" --set "imageTags.$app=${IMAGE_TAG:-check}" > "$dir/$app.yaml"
  done
  # Argo CD's Applications for this environment (#129).
  helm template paylink deploy/argocd/apps --set environment="$env" > "$dir/argocd-apps.yaml"
  echo "== $env"
  # cert-manager's, Traefik's and Argo CD's kinds (ClusterIssuer, Middleware, Application) from
  # the community CRD catalog,
  # at a fixed commit so the check can't change under us.
  kubeconform -strict -summary -kubernetes-version "$K8S_VERSION" -schema-location default \
    -schema-location "https://raw.githubusercontent.com/datreeio/CRDs-catalog/$CRDS_CATALOG/{{.Group}}/{{.ResourceKind}}_{{.ResourceAPIVersion}}.json" \
    "$dir"
  connection_budget "$dir"
done
