#!/usr/bin/env bash
# Creates local development secrets. Safe to run again: it never overwrites what exists.
#   - deploy/secrets/auth-signing-key.pem: RSA 2048 key that signs auth-service's tokens
#   - deploy/.env: random client secrets for the services that call auth-service, and the
#     key onboarding-service hashes one-time codes with, the local demo partner's secret, and the
#     key momo-simulator signs its webhook callbacks with
# Both paths are ignored by git. Never use these files outside your machine.
set -euo pipefail

deploy="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
key="$deploy/secrets/auth-signing-key.pem"
env_file="$deploy/.env"

mkdir -p "$deploy/secrets"
chmod 700 "$deploy/secrets"
if [[ -f "$key" ]]; then
  echo "kept    $key"
else
  (umask 077 && openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$key" 2>/dev/null)
  echo "created $key"
fi

touch "$env_file"
chmod 600 "$env_file"
for name in TRANSFER_SERVICE_CLIENT_SECRET ONBOARDING_SERVICE_CLIENT_SECRET NOTIFICATION_SERVICE_CLIENT_SECRET ONBOARDING_OTP_KEY DEMO_PARTNER_CLIENT_SECRET MOMO_WEBHOOK_SECRET; do
  if grep -q "^${name}=." "$env_file"; then
    echo "kept    $name in $env_file"
  else
    sed -i.bak "/^${name}=/d" "$env_file" && rm -f "$env_file.bak"
    echo "${name}=$(openssl rand -hex 32)" >> "$env_file"
    echo "added   $name to $env_file"
  fi
done
