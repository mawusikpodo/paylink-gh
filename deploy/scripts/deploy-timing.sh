#!/usr/bin/env bash
# Merge to running (#129): how long from merging a PR to its new pods being ready.
#
#   deploy/scripts/deploy-timing.sh watch [<count>]    # waits for <count> deploys (3), one line each
#
# Watches deploy/k3s on GitHub. For each tag commit that changes at least one app, it takes:
#   merged     the PR's merge time (GitHub API)
#   tagged     the tag commit's time on deploy/k3s (CI's Deploy job)
#   ready      the last of those apps' new pods to pass readiness (their Ready condition), on the
#              cluster in KUBECONFIG (k3d's Argo CD rehearsal, until the k3s node exists)
# Results go to ~/.local/share/paylink/deploy-timing/timings.tsv, one row per deploy, kept across runs.
set -euo pipefail
cd "$(dirname "$0")/../.."
eval "$(deploy/scripts/k8s-tools.sh env)"

REPO=mawusikpodo/paylink-gh
BRANCH=deploy/k3s
# Outside target/, which ./mvnw clean would empty mid-measurement.
out=${OUT:-$HOME/.local/share/paylink/deploy-timing}
mkdir -p "$out"
tsv=$out/timings.tsv
[[ -f $tsv ]] || printf 'pr\tcommit\tapps\tmerged\ttagged\tready\tmerge_to_tag_s\ttag_to_ready_s\tmerge_to_ready_s\n' > "$tsv"
log() { echo "[$(date -u +%H:%M:%S)] $*" >&2; }
secs() { date -u -d "$1" +%s; }

# ready_time <full commit> <app...>: the latest Ready time of the apps' pods on that tag, once every
# app's rollout is complete; empty before.
ready_time() {
  local commit=$1 app latest=0 t; shift
  for app in "$@"; do
    local d
    d=$(kubectl -n paylink get deploy "$app" -o jsonpath='{.spec.template.spec.containers[0].image} {.metadata.generation} {.status.observedGeneration} {.spec.replicas} {.status.updatedReplicas} {.status.readyReplicas} {.status.replicas}' 2> /dev/null) || return 0
    read -r image gen obs want updated ready total <<< "$d"
    [[ $image == *":$commit" && $gen == "$obs" && $updated == "$want" && $ready == "$want" && $total == "$want" ]] || return 0
    for t in $(kubectl -n paylink get pods -l "app.kubernetes.io/name=$app" \
                 -o jsonpath='{range .items[*]}{.spec.containers[0].image}{" "}{range .status.conditions[?(@.type=="Ready")]}{.lastTransitionTime}{end}{"\n"}{end}' \
               | awk -v c=":$commit" 'index($1, c) {print $2}'); do
      if (( $(secs "$t") > latest )); then latest=$(secs "$t"); fi
    done
  done
  if (( latest > 0 )); then date -u -d "@$latest" +%Y-%m-%dT%H:%M:%SZ; fi
  return 0
}

watch() {
  # START: a deploy commit to count from instead of now (to replay or backfill).
  local want=${1:-3} seen last=${START:-} sha
  seen=$(( $(wc -l < "$tsv") - 1 ))
  declare -A pending=()   # tag commit -> "pr commit tagged apps..."
  log "Watching $BRANCH; $seen recorded, stopping at $want"
  while (( seen < want )); do
    # It runs for hours: a network blip (DNS, GitHub) is retried on the next round, not fatal.
    sha=$(git ls-remote "https://github.com/$REPO.git" "refs/heads/$BRANCH" 2>/dev/null | cut -f1) || sha=""
    if [[ -n $sha && $sha != "$last" ]]; then
      if ! git fetch -q origin "$BRANCH" 2>/dev/null; then
        log "fetch failed, retrying"; sleep 15; continue
      fi
      local c
      for c in $(git rev-list --first-parent ${last:+"$last.."}FETCH_HEAD -- deploy/helm/environments/k3s/images.yaml | head -20); do
        [[ -z $last ]] && break          # the first look only sets the starting point
        local subject body source pr apps tagged
        subject=$(git log -1 --format=%s "$c")
        [[ $subject =~ ^Deploy\ [0-9a-f]{7}(\ from\ \#([0-9]+))?:\ (.*)$ ]] || continue
        pr=${BASH_REMATCH[2]}; apps=${BASH_REMATCH[3]}
        [[ $apps == "no app changed" ]] && { log "$subject: nothing rolls, not timed"; continue; }
        body=$(git log -1 --format=%b "$c")
        source=$(sed -nE 's/^Source: ([0-9a-f]{40}).*/\1/p' <<< "$body")
        tagged=$(git log -1 --format=%cI "$c")
        # Seen long after it was pushed: the laptop, and k3d with it, was asleep, so the rollout's
        # time would be the sleep's. Polled every 15 s, a deploy is normally seen within a minute.
        if (( $(date +%s) - $(secs "$tagged") > ${LATE:-120} )); then
          log "$subject: seen $(( $(date +%s) - $(secs "$tagged") )) s after it was pushed (asleep?), not timed"
          continue
        fi
        pending[$c]="$pr|$source|$tagged|$apps"
        log "New deploy: $subject"
      done
      last=$sha
    fi
    local k
    for k in "${!pending[@]}"; do
      IFS='|' read -r pr source tagged apps_list <<< "${pending[$k]}"
      local app_arr ready; read -ra app_arr <<< "$apps_list"
      ready=$(ready_time "$source" "${app_arr[@]}")
      [[ -n $ready ]] || continue
      local merged=""
      if [[ -n $pr ]] && ! merged=$(gh api "repos/$REPO/pulls/$pr" --jq .merged_at 2>/dev/null); then
        log "#$pr: GitHub unreachable, retrying"; continue
      fi
      local m t r; t=$(secs "$tagged"); r=$(secs "$ready")
      if [[ -n $merged ]]; then m=$(secs "$merged"); else m=$t; fi
      printf '%s\t%s\t%s\t%s\t%s\t%s\t%d\t%d\t%d\n' "${pr:--}" "${source:0:7}" "${apps_list// /,}" \
        "${merged:--}" "$tagged" "$ready" $(( t - m )) $(( r - t )) $(( r - m )) >> "$tsv"
      log "#$pr ${source:0:7} ready: merge to running $(( r - m )) s ($(( t - m )) s to the tag commit, $(( r - t )) s to ready)"
      unset "pending[$k]"
      seen=$(( seen + 1 ))
    done
    sleep 15
  done
  column -t -s $'\t' "$tsv"
}

case ${1:-} in
  watch) watch "${2:-3}" ;;
  *) sed -n '2,12p' "$0" | sed 's/^# \{0,1\}//' >&2; exit 2 ;;
esac
