#!/usr/bin/env bash
# Scans PayLink for vulnerable dependencies (Trivy) and for secrets in git history (gitleaks), with
# pinned tools checked against their published SHA-256 (ADR 005, #81, #82). CI runs the same script.
#
#   ./mvnw clean package -DskipTests && npm ci --prefix docs/portal
#   deploy/scripts/security-scan.sh deps      # the built Boot jars and the portal's npm tools
#   deploy/scripts/security-scan.sh secrets   # every commit, with .gitleaks.toml
#   deploy/scripts/security-scan.sh           # both
#
# Reports go to target/security/. `deps` fails on a HIGH or CRITICAL finding that has a fixed
# version, unless .trivyignore.yaml accepts it and its expired_at date has not passed; every
# finding, whatever its severity, is in the reports. `secrets` fails on any finding.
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

deps() {
  local trivy target name failed=0
  trivy=$(fetch aquasecurity/trivy "v$TRIVY_VERSION" "trivy_${TRIVY_VERSION}_Linux-64bit.tar.gz" \
    "trivy_${TRIVY_VERSION}_checksums.txt" trivy)
  export TRIVY_CACHE_DIR=${TRIVY_CACHE_DIR:-$tools/trivy-cache}
  shopt -s nullglob
  local targets=(services/*/target/*-SNAPSHOT.jar simulators/*/target/*-SNAPSHOT.jar)
  (( ${#targets[@]} )) || { echo "No jars: run ./mvnw clean package -DskipTests first" >&2; exit 2; }
  [[ -d docs/portal/node_modules ]] || { echo "Run npm ci --prefix docs/portal first" >&2; exit 2; }
  targets+=(docs/portal)
  "$trivy" image --quiet --download-db-only
  "$trivy" image --quiet --download-java-db-only
  for target in "${targets[@]}"; do
    if [[ $target == *.jar ]]; then
      name=$(basename "$(dirname "$(dirname "$target")")")
      set -- rootfs "$target"
    else
      name=portal
      set -- fs --include-dev-deps "$target"
    fi
    # Everything, for the record (docs/security.md).
    "$trivy" "$1" --quiet --skip-db-update --skip-java-db-update --scanners vuln --format json \
      --output "$out/trivy-$name.json" "${@:2}"
    # The gate: high or critical with a fix, less accepted findings that have not expired.
    if ! "$trivy" "$1" --quiet --skip-db-update --skip-java-db-update --scanners vuln \
        --severity HIGH,CRITICAL --ignore-unfixed --ignorefile .trivyignore.yaml \
        --exit-code 1 --format table --output "$out/gate-$name.txt" "${@:2}"; then
      failed=1
      echo "::error::$name has HIGH or CRITICAL findings with a fix; see $out/gate-$name.txt" >&2
      cat "$out/gate-$name.txt" >&2
    fi
  done
  python3 - "$out" <<'EOF'
import collections, glob, json, sys
for path in sorted(glob.glob(f"{sys.argv[1]}/trivy-*.json")):
    report = json.load(open(path))
    found = collections.Counter(v["Severity"] for r in report.get("Results") or []
                                for v in r.get("Vulnerabilities") or [])
    print(f"{path.split('trivy-')[1][:-5]:22} " + (", ".join(f"{n} {s}" for s, n in sorted(found.items())) or "none"))
EOF
  return $failed
}

secrets() {
  local gitleaks
  gitleaks=$(fetch gitleaks/gitleaks "v$GITLEAKS_VERSION" "gitleaks_${GITLEAKS_VERSION}_linux_x64.tar.gz" \
    "gitleaks_${GITLEAKS_VERSION}_checksums.txt" gitleaks)
  # The whole history is about 1.5 MB and takes under a second, so every run scans all of it.
  "$gitleaks" git . --config .gitleaks.toml --redact --no-banner \
    --report-format json --report-path "$out/gitleaks.json"
}

case ${1:-all} in
  deps) deps ;;
  secrets) secrets ;;
  all) status=0; deps || status=$?; secrets || status=$?; exit $status ;;
  *) echo "usage: $0 [deps|secrets]" >&2; exit 2 ;;
esac
