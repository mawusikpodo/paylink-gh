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

helm lint --strict "$helm_dir/paylink-app" -f "$helm_dir/values/api-gateway.yaml" --set image.tag=check
helm lint --strict "$helm_dir/paylink-data"
helm lint --strict "$helm_dir/paylink-edge"

for env in k3d k3s; do
  dir=$out/$env
  mkdir -p "$dir"
  cp "$helm_dir/namespace.yaml" "$dir/namespace.yaml"
  helm template data "$helm_dir/paylink-data" -n paylink -f "$helm_dir/environments/$env/data.yaml" > "$dir/paylink-data.yaml"
  helm template edge "$helm_dir/paylink-edge" -f "$helm_dir/environments/$env/edge.yaml" > "$dir/paylink-edge.yaml"
  for app in "${apps[@]}"; do
    files=(-f "$helm_dir/values/$app.yaml" -f "$helm_dir/environments/$env/common.yaml")
    [[ -f $helm_dir/environments/$env/$app.yaml ]] && files+=(-f "$helm_dir/environments/$env/$app.yaml")
    # k3s's tag comes from the deploy branch (#129); any tag renders the same objects.
    helm template "$app" "$helm_dir/paylink-app" -n paylink "${files[@]}" --set image.tag="${IMAGE_TAG:-check}" > "$dir/$app.yaml"
  done
  echo "== $env"
  # cert-manager's and Traefik's kinds (ClusterIssuer, Middleware) from the community CRD catalog,
  # at a fixed commit so the check can't change under us.
  kubeconform -strict -summary -kubernetes-version "$K8S_VERSION" -schema-location default \
    -schema-location "https://raw.githubusercontent.com/datreeio/CRDs-catalog/$CRDS_CATALOG/{{.Group}}/{{.ResourceKind}}_{{.ResourceAPIVersion}}.json" \
    "$dir"
done
