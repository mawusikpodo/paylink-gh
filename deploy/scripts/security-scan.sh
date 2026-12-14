#!/usr/bin/env bash
# Scans PayLink for vulnerable dependencies (Trivy, on the built Spring Boot jars) and for secrets in
# git history (gitleaks), with pinned tools checked against their published SHA-256 (ADR 005, #81).
#
#   ./mvnw clean package -DskipTests   # build the jars first
#   deploy/scripts/security-scan.sh    # reports in target/security/
#
# Exits non-zero if gitleaks finds a secret. Trivy reports every finding here; failing on them is #82.
set -euo pipefail
cd "$(dirname "$0")/../.."

TRIVY_VERSION=0.77.0      # immutable release; v0.69.4 to v0.69.6 were compromised (GHSA-69fq-xp46-6x23)
GITLEAKS_VERSION=8.30.1
out=target/security
tools=${PAYLINK_TOOLS_DIR:-$HOME/.cache/paylink-tools}
mkdir -p "$out" "$tools"

fetch() { # repo tag asset checksums-file binary
  local repo=$1 tag=$2 asset=$3 sums=$4 bin=$5 dir="$tools/$5-${2#v}"
  if [[ ! -x $dir/$bin ]]; then
    mkdir -p "$dir"
    curl -fsSL --retry 3 -o "$dir/$asset" "https://github.com/$repo/releases/download/$tag/$asset"
    curl -fsSL --retry 3 -o "$dir/$sums" "https://github.com/$repo/releases/download/$tag/$sums"
    (cd "$dir" && grep " $asset\$" "$sums" | sha256sum -c --quiet)
    tar -xzf "$dir/$asset" -C "$dir" "$bin"
  fi
  echo "$dir/$bin"
}

trivy=$(fetch aquasecurity/trivy "v$TRIVY_VERSION" "trivy_${TRIVY_VERSION}_Linux-64bit.tar.gz" \
  "trivy_${TRIVY_VERSION}_checksums.txt" trivy)
gitleaks=$(fetch gitleaks/gitleaks "v$GITLEAKS_VERSION" "gitleaks_${GITLEAKS_VERSION}_linux_x64.tar.gz" \
  "gitleaks_${GITLEAKS_VERSION}_checksums.txt" gitleaks)

shopt -s nullglob
jars=(services/*/target/*-SNAPSHOT.jar simulators/*/target/*-SNAPSHOT.jar)
(( ${#jars[@]} )) || { echo "No jars: run ./mvnw clean package -DskipTests first" >&2; exit 2; }
export TRIVY_CACHE_DIR=${TRIVY_CACHE_DIR:-$tools/trivy-cache}
for jar in "${jars[@]}"; do
  module=$(basename "$(dirname "$(dirname "$jar")")")
  "$trivy" rootfs --quiet --scanners vuln --format json --output "$out/trivy-$module.json" "$jar"
  "$trivy" convert --quiet --format table --output "$out/trivy-$module.txt" "$out/trivy-$module.json"
done
grep -h "^Total:" "$out"/trivy-*.txt | sort | uniq -c || true

"$gitleaks" git . --config .gitleaks.toml --redact --no-banner \
  --report-format json --report-path "$out/gitleaks.json"
