#!/usr/bin/env bash
# #87: the escaped defects of one release, as a Markdown section for its notes and docs/metrics.md.
#
#   deploy/scripts/escaped-defects.sh v0.4.0      # needs gh, authenticated, and the tags fetched
#   deploy/scripts/escaped-defects.sh HEAD        # what the next release would count
#
# An escaped defect is a bug found after its change merged: an issue labelled found-after-merge.
# A release counts those opened after the previous v* tag (or ever, for the first release) and up to
# its own tag's commit time. Each one says whether it was fixed before the release.
set -euo pipefail
cd "$(dirname "$0")/../.."

tag=${1:?usage: escaped-defects.sh <tag or ref>}
until=$(TZ=UTC git log -1 --date=format-local:%Y-%m-%dT%H:%M:%SZ --format=%cd "$tag^{commit}")
previous=$(git describe --tags --abbrev=0 --match 'v*' "$tag^" 2>/dev/null || true)
since=${previous:+$(TZ=UTC git log -1 --date=format-local:%Y-%m-%dT%H:%M:%SZ --format=%cd "$previous^{commit}")}

defects=$(gh issue list --label found-after-merge --state all --limit 500 \
  --json number,title,createdAt,closedAt,state \
  | jq --arg since "${since:-1970-01-01T00:00:00Z}" --arg until "$until" '
      def t: sub("\\.[0-9]+"; "") | fromdateiso8601;
      [.[] | select((.createdAt | t) > ($since | t) and (.createdAt | t) <= ($until | t))]
      | sort_by(.number)')
count=$(jq length <<< "$defects")
fixed=$(jq --arg until "$until" '[.[] | select(.closedAt != null and .closedAt <= $until)] | length' <<< "$defects")

echo "## Escaped defects"
echo
if [[ -n $previous ]]; then
  echo "Bugs found after their change merged (label \`found-after-merge\`), opened since $previous: **$count**, $fixed of them fixed in this release."
else
  echo "Bugs found after their change merged (label \`found-after-merge\`), opened before this first release: **$count**, $fixed of them fixed in it."
fi
if (( count > 0 )); then
  echo
  echo "| Issue | Bug | Fixed in this release |"
  echo "| --- | --- | --- |"
  jq -r --arg until "$until" '.[] | "| #\(.number) | \(.title | gsub("\\|"; "\\|")) | \(if .closedAt != null and .closedAt <= $until then "yes" else "no, open" end) |"' <<< "$defects"
fi
