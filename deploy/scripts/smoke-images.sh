#!/usr/bin/env bash
# Starts every PayLink image beside Postgres, Redis and Kafka, with ADR 006's memory limits, and
# checks each one's readiness and liveness probes (#123). CI runs it on amd64 and arm64.
#
#   deploy/scripts/dev-secrets.sh             # once: deploy/.env and the signing key
#   deploy/scripts/build-images.sh            # the images, tagged IMAGE_TAG (default local)
#   deploy/scripts/smoke-images.sh
#
# Leaves the infrastructure running (docker compose ... down to stop it); removes its containers.
set -euo pipefail
cd "$(dirname "$0")/../.."
root=$PWD
TAG=${IMAGE_TAG:-local}
REGISTRY=${IMAGE_REGISTRY:+$IMAGE_REGISTRY/}
compose=(docker compose -f deploy/docker-compose.yml)
issuer=http://auth-service:9000

[[ -f deploy/.env && -f deploy/secrets/auth-signing-key.pem ]] \
  || { echo "Run deploy/scripts/dev-secrets.sh first" >&2; exit 2; }
"${compose[@]}" up -d --wait postgres redis kafka
network=$("${compose[@]}" ps -q postgres | xargs docker inspect \
  --format '{{range $name, $_ := .NetworkSettings.Networks}}{{$name}}{{end}}')

# app memory management-port health-path
apps=(
  "auth-service 512m 9000 /actuator/health"
  "account-service 512m 8081 /actuator/health"
  "transfer-service 768m 8082 /actuator/health"
  "onboarding-service 512m 8083 /actuator/health"
  "notification-service 512m 8184 /admin/health"
  "api-gateway 512m 8180 /actuator/health"
  "momo-simulator 384m 8185 /admin/health"
  "ghipss-simulator 384m 8186 /admin/health"
)
containers=()
cleanup() { ((${#containers[@]})) && docker rm -f "${containers[@]}" > /dev/null 2>&1; true; }
trap cleanup EXIT

for entry in "${apps[@]}"; do
  read -r app mem _ _ <<< "$entry"
  docker rm -f "smoke-$app" > /dev/null 2>&1 || true
  # auth-service reads the signing key from deploy/secrets (mode 700), so it runs as this user in
  # group 0, the way OpenShift picks a UID. The rest run as the image's own user, 10001.
  key=()
  [[ $app == auth-service ]] && key=(--user "$(id -u):0" -v "$root/deploy/secrets:/secrets:ro"
                                     -e PAYLINK_AUTH_SIGNING_KEY=/secrets/auth-signing-key.pem)
  docker run -d --name "smoke-$app" --network "$network" --network-alias "$app" \
    --memory "$mem" --cpus 2 --env-file deploy/.env "${key[@]}" \
    -e MANAGEMENT_ENDPOINT_HEALTH_PROBES_ENABLED=true \
    -e DB_HOST=postgres -e KAFKA_BOOTSTRAP_SERVERS=kafka:29092 -e REDIS_URL=redis://redis:6379 \
    -e PAYLINK_AUTH_ISSUER=$issuer -e PAYLINK_AUTH_JWKS_URI=$issuer/oauth2/jwks -e PAYLINK_AUTH_URL=$issuer \
    -e ACCOUNT_SERVICE_URL=http://account-service:8081 -e TRANSFER_SERVICE_URL=http://transfer-service:8082 \
    -e ONBOARDING_SERVICE_URL=http://onboarding-service:8083 \
    -e MOMO_URL=http://momo-simulator:8085 -e GHIPSS_URL=http://ghipss-simulator:8086 \
    -e MOMO_CALLBACK_URL=http://transfer-service:8082/internal/rails/momo/callbacks \
    "${REGISTRY}paylink-$app:$TAG" > /dev/null
  containers+=("smoke-$app")
  # The others fetch auth-service's keys as they start.
  [[ $app == auth-service ]] && sleep 20
done

failed=0
for entry in "${apps[@]}"; do
  read -r app _ port path <<< "$entry"
  status=down
  for _ in $(seq 1 90); do
    if [[ $(docker inspect -f '{{.State.Running}}' "smoke-$app") != true ]]; then status=exited; break; fi
    ready=$(docker exec "smoke-$app" curl -fs "localhost:$port$path/readiness" 2>/dev/null || true)
    live=$(docker exec "smoke-$app" curl -fs "localhost:$port$path/liveness" 2>/dev/null || true)
    if [[ $ready == *'"UP"'* && $live == *'"UP"'* ]]; then status=up; break; fi
    sleep 2
  done
  uid=$(docker exec "smoke-$app" id -u 2>/dev/null || echo -)
  arch=$(docker image inspect -f '{{.Architecture}}' "${REGISTRY}paylink-$app:$TAG")
  printf '%-22s %-6s %-6s uid=%s\n' "$app" "$arch" "$status" "$uid"
  if [[ $status != up ]]; then
    failed=1
    echo "::error::$app did not become ready and live ($status); its last log lines:" >&2
    docker logs --tail 30 "smoke-$app" >&2 || true
  fi
done
exit $failed
