#!/usr/bin/env bash
# Builds a container image for each PayLink application from the jars the last Maven build made
# (ADR 006, #121). Run `./mvnw install -DskipTests` (or a full verify) first.
#
#   deploy/scripts/build-images.sh                      # every app, this machine's platform, into Docker
#   deploy/scripts/build-images.sh account-service      # just one
#   PLATFORMS=linux/amd64,linux/arm64 deploy/scripts/build-images.sh
#                                                       # both platforms, as an OCI archive per app in
#                                                       # target/images/ (Docker can't load a multi-arch image).
#                                                       # The image's security-update step runs on each
#                                                       # platform: another platform needs QEMU
#                                                       # (docker run --privileged tonistiigi/binfmt --install arm64)
#
# TAG (default: local) and REGISTRY (default: none, so images are paylink-<app>:<tag>) set the name;
# IMAGE_TAG and IMAGE_REGISTRY, which the scan, smoke and load scripts read, work too.
# PUSH=1 with PLATFORMS pushes to REGISTRY instead, with an SBOM and build provenance attached (CI,
# #123). REVISION (a commit) is recorded as the image's org.opencontainers.image.revision label.
set -euo pipefail
cd "$(dirname "$0")/../.."

APPS=(api-gateway auth-service account-service transfer-service onboarding-service
      notification-service momo-simulator ghipss-simulator)
[ $# -gt 0 ] && APPS=("$@")
TAG=${TAG:-${IMAGE_TAG:-local}}
REGISTRY=${REGISTRY:-${IMAGE_REGISTRY:-}}
REGISTRY=${REGISTRY:+$REGISTRY/}
PLATFORMS=${PLATFORMS:-}
PUSH=${PUSH:-}
REVISION=${REVISION:-$(git rev-parse HEAD 2>/dev/null || echo unknown)}
[[ -z $PUSH || ( -n $PLATFORMS && -n $REGISTRY ) ]] || { echo "PUSH needs PLATFORMS and REGISTRY" >&2; exit 2; }

module_dir() {
  if [ -d "services/$1" ]; then echo "services/$1"; elif [ -d "simulators/$1" ]; then echo "simulators/$1"
  else echo "Unknown application: $1" >&2; exit 2; fi
}

if [ -n "$PLATFORMS" ]; then
  # The default "docker" driver builds one platform at a time; a container builder builds several.
  docker buildx inspect paylink-multiarch >/dev/null 2>&1 \
    || docker buildx create --name paylink-multiarch --driver docker-container >/dev/null
  mkdir -p target/images
fi

for app in "${APPS[@]}"; do
  dir=$(module_dir "$app")
  jar=$(cd "$dir/target" && ls ./*.jar 2>/dev/null | grep -v -- '-plain\.jar$' | head -1 || true)
  [ -n "$jar" ] || { echo "No jar in $dir/target: run ./mvnw install -DskipTests first" >&2; exit 1; }
  image="${REGISTRY}paylink-$app:$TAG"
  args=(-f deploy/docker/Dockerfile --build-arg "APP=$app" --build-arg "JAR=${jar#./}" -t "$image")
  args+=(--label "org.opencontainers.image.revision=$REVISION")
  if [ -n "$PUSH" ]; then
    docker buildx build --builder paylink-multiarch --platform "$PLATFORMS" "${args[@]}" \
      --sbom=true --provenance=mode=max --push "$dir/target"
    echo "$image ($PLATFORMS) pushed"
  elif [ -n "$PLATFORMS" ]; then
    docker buildx build --builder paylink-multiarch --platform "$PLATFORMS" "${args[@]}" \
      --output "type=oci,dest=target/images/paylink-$app.oci.tar" "$dir/target"
    echo "$image ($PLATFORMS) -> target/images/paylink-$app.oci.tar"
  else
    docker buildx build --load "${args[@]}" "$dir/target"
    echo "$image"
  fi
done
