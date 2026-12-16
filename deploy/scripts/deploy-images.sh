#!/usr/bin/env bash
# What to deploy after a merge (#129, ADR 006): only the apps whose content changed.
#
#   deploy/scripts/deploy-images.sh keys > keys.txt
#       Each app's content key: sha256 of its jar and of the Dockerfile (which pins the JRE base).
#       Jars are reproducible (project.build.outputTimestamp), so unchanged sources give an
#       unchanged key. Needs the jars (./mvnw package).
#
#   DEPLOY_BRANCH=deploy/k3s ENVIRONMENT=k3s deploy/scripts/deploy-images.sh bump keys.txt <commit> [<pr>]
#       Compares the keys with deploy/helm/environments/<env>/images.yaml on the deploy branch. For
#       each app whose key changed (or that has none yet), sets its tag to <commit>. Commits once,
#       naming the commit, the PR and the apps, and pushes; retries if another merge got there first.
#       Nothing to commit when no app changed. Run from a checkout with push rights to the branch.
#       The file records the commit it was written for. A bump for a commit that commit already
#       contains (an older merge whose job finished late) changes nothing: it would deploy old code.
#
# Not covered by the key: an Ubuntu update applied by the image's apt-get upgrade step. An app picks
# it up at its next change; a new JRE base (the pinned digest in the Dockerfile) rolls every app.
set -euo pipefail
cd "$(dirname "$0")/../.."

APPS=(api-gateway auth-service account-service transfer-service onboarding-service
      notification-service momo-simulator ghipss-simulator)

module_dir() { if [[ -d services/$1 ]]; then echo "services/$1"; else echo "simulators/$1"; fi; }

keys() {
  local app jar docker
  docker=$(sha256sum deploy/docker/Dockerfile | cut -d' ' -f1)
  for app in "${APPS[@]}"; do
    jar=$(ls "$(module_dir "$app")"/target/*.jar 2> /dev/null | grep -v -- '-plain\.jar$' | head -1 || true)
    [[ -n $jar ]] || { echo "No jar for $app: ./mvnw package -DskipTests first" >&2; exit 1; }
    printf '%s %s\n' "$app" "$(printf '%s %s' "$(sha256sum "$jar" | cut -d' ' -f1)" "$docker" | sha256sum | cut -c1-16)"
  done
}

# value <file> <section> <app>: the app's value under a top-level section of images.yaml.
value() {
  [[ -f $1 ]] || return 0
  awk -v s="$2:" -v k="  $3:" '$0 == s {in_s = 1; next} /^[^ #]/ {in_s = 0}
       in_s && index($0, k) == 1 {v = substr($0, length(k) + 1); gsub(/[ "]/, "", v); print v}' "$1"
}

bump() {
  local keys_file=$1 commit=$2 pr=${3:-} branch=${DEPLOY_BRANCH:?} env=${ENVIRONMENT:?}
  local file=deploy/helm/environments/$env/images.yaml attempt deployed
  [[ $commit =~ ^[0-9a-f]{40}$ ]] || { echo "Not a full commit id: $commit" >&2; exit 2; }
  # Global, for the exit trap.
  work=$(mktemp -d) orphan=deploy-images-$$
  trap 'git worktree remove --force "$work" > /dev/null 2>&1 || true; rm -rf "$work"; git branch -qD "$orphan" 2> /dev/null || true' EXIT
  for attempt in 1 2 3 4 5; do
    rm -rf "$work"
    if git fetch -q origin "$branch" 2> /dev/null; then
      git worktree add -q --detach "$work" FETCH_HEAD
    else
      # The first deploy: the branch starts empty, apart from this file.
      git worktree add -q --detach "$work" HEAD
      (cd "$work" && git checkout -q --orphan "$orphan" && git rm -rq --cached . && git clean -fdxq)
    fi
    deployed=$(sed -nE 's/^sourceCommit: "?([0-9a-f]{40})"?/\1/p' "$work/$file" 2> /dev/null || true)
    if [[ -n $deployed && $deployed != "$commit" ]]; then
      git cat-file -e "$deployed^{commit}" 2> /dev/null || git fetch -q origin "$deployed" 2> /dev/null || true
      if git merge-base --is-ancestor "$commit" "$deployed" 2> /dev/null; then
        echo "${commit:0:7} is older than what is deployed (${deployed:0:7}), which contains it: nothing to do"
        return 0
      fi
    fi
    local changed=() app key old_key tag tags="" contents=""
    while read -r app key; do
      old_key=$(value "$work/$file" contentKeys "$app")
      tag=$(value "$work/$file" imageTags "$app")
      if [[ $key != "$old_key" || -z $tag ]]; then changed+=("$app"); tag=$commit; fi
      tags+="  $app: \"$tag\""$'\n'; contents+="  $app: \"$key\""$'\n'
    done < "$keys_file"
    if (( ${#changed[@]} == 0 )); then echo "No app changed: nothing to deploy"; return 0; fi
    mkdir -p "$work/$(dirname "$file")"
    { echo "# Written by CI after publishing the images (deploy/scripts/deploy-images.sh, #129). Argo CD"
      echo "# reads it beside the charts from main. Do not edit by hand: roll back with git revert."
      echo "# The newest commit deployed: an older one's late bump is ignored."
      echo "sourceCommit: \"$commit\""
      echo "imageTags:"; printf '%s' "$tags"
      echo "# Each app's content (its jar and the Dockerfile): a tag changes only when this does."
      echo "contentKeys:"; printf '%s' "$contents"; } > "$work/$file"
    local subject="Deploy ${commit:0:7}${pr:+ from #$pr}: ${changed[*]}"
    (cd "$work"
     git add "$file"
     git -c user.name="${GIT_AUTHOR_NAME:-paylink-ci}" -c user.email="${GIT_AUTHOR_EMAIL:-paylink-ci@users.noreply.github.com}" \
       commit -q -m "$subject" -m "Source: $commit${pr:+ (PR #$pr)}" -m "Apps: ${changed[*]}"
     git push -q origin "HEAD:refs/heads/$branch") && { echo "$subject"; return 0; }
    echo "Push refused (attempt $attempt): another deploy got there first; again" >&2
    git worktree remove --force "$work" > /dev/null 2>&1 || true
    git branch -qD "$orphan" 2> /dev/null || true
    sleep $(( attempt * 2 ))
  done
  echo "Could not push to $branch" >&2; exit 1
}

case ${1:-} in
  keys) keys ;;
  bump) [[ $# -ge 3 ]] || { echo "usage: $0 bump <keys file> <commit> [<pr>]" >&2; exit 2; }; bump "$2" "$3" "${4:-}" ;;
  *) sed -n '2,16p' "$0" | sed 's/^# \{0,1\}//' >&2; exit 2 ;;
esac
