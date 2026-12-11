#!/usr/bin/env bash
# Renders Kong's declarative config (#33) from deploy/kong/kong.template.yml.
#   deploy/scripts/kong-config.sh [signing-key.pem] [output.yml]
# Defaults: deploy/secrets/auth-signing-key.pem (from dev-secrets.sh) and deploy/kong/kong.yml.
# Only the public half of the key is written. Settings, with their defaults:
#   KONG_UPSTREAM=http://host.docker.internal:8081   account-service, as Kong's container sees it
#   KONG_REDIS_HOST=redis  KONG_REDIS_PORT=6379
#   KONG_DEFAULT_PER_MINUTE=60  KONG_DEMO_PARTNER_PER_MINUTE=120
set -euo pipefail

deploy="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
key="${1:-$deploy/secrets/auth-signing-key.pem}"
out="${2:-$deploy/kong/kong.yml}"
template="$deploy/kong/kong.template.yml"

if [[ ! -f "$key" ]]; then
  echo "No signing key at $key: run deploy/scripts/dev-secrets.sh first" >&2
  exit 1
fi
public_key="$(openssl pkey -in "$key" -pubout)"

number() {
  [[ "$2" =~ ^[1-9][0-9]*$ ]] || { echo "$1 must be a positive whole number, not '$2'" >&2; exit 1; }
}
number KONG_DEFAULT_PER_MINUTE "${KONG_DEFAULT_PER_MINUTE:=60}"
number KONG_DEMO_PARTNER_PER_MINUTE "${KONG_DEMO_PARTNER_PER_MINUTE:=120}"
number KONG_REDIS_PORT "${KONG_REDIS_PORT:=6379}"

PUBLIC_KEY="$public_key" \
UPSTREAM="${KONG_UPSTREAM:-http://host.docker.internal:8081}" \
REDIS_HOST="${KONG_REDIS_HOST:-redis}" \
REDIS_PORT="$KONG_REDIS_PORT" \
DEFAULT_PER_MINUTE="$KONG_DEFAULT_PER_MINUTE" \
DEMO_PARTNER_PER_MINUTE="$KONG_DEMO_PARTNER_PER_MINUTE" \
awk '
  /^__PUBLIC_KEY__$/ {
    n = split(ENVIRON["PUBLIC_KEY"], lines, "\n")
    for (i = 1; i <= n; i++) print "          " lines[i]
    next
  }
  {
    split("UPSTREAM REDIS_HOST REDIS_PORT DEFAULT_PER_MINUTE DEMO_PARTNER_PER_MINUTE", names, " ")
    for (i in names) gsub("__" names[i] "__", ENVIRON[names[i]])
    print
  }
' "$template" > "$out.tmp"

if grep -q '__[A-Z_]*__' "$out.tmp"; then
  echo "Unfilled placeholder in $out.tmp" >&2
  exit 1
fi
mv "$out.tmp" "$out"
echo "wrote   $out"
