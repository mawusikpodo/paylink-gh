#!/usr/bin/env bash
# Prints line and branch coverage per module from the JaCoCo reports of the last build, next to each
# module's floor from its POM (#77). Run after `./mvnw clean verify`: JaCoCo appends to
# target/jacoco.exec, so without `clean` old runs count too and the figures come out too high.
set -euo pipefail
cd "$(dirname "$0")/../.."
printf '%-22s %8s %8s %10s %10s\n' module line% branch% line-floor branch-floor
for csv in */*/target/site/jacoco/jacoco.csv; do
  [ -f "$csv" ] || continue
  module=$(echo "$csv" | cut -d/ -f2)
  pom=$(dirname "$(dirname "$(dirname "$(dirname "$csv")")")")/pom.xml
  floor() { sed -n "s:.*<jacoco\.$1\.minimum>\(.*\)</jacoco\.$1\.minimum>.*:\1:p" "$pom" | head -1; }
  awk -F, -v m="$module" -v lf="$(floor line)" -v bf="$(floor branch)" '
    NR > 1 { bm += $6; bc += $7; lm += $8; lc += $9 }
    END {
      printf "%-22s %8.2f %8.2f %10s %10s\n", m, 100 * lc / (lc + lm),
             (bc + bm) ? 100 * bc / (bc + bm) : 100, lf ? lf * 100 : "-", bf ? bf * 100 : "-"
    }' "$csv"
done
