#!/usr/bin/env bash
# What the cluster runs (#129, ADR 006): the deploy branch, which Argo CD syncs as one revision.
#
#   deploy/scripts/deploy-images.sh keys > keys.txt
#       Each app's content key: sha256 of its jar and of the Dockerfile (which pins the JRE base).
#       Jars are reproducible (project.build.outputTimestamp), so unchanged sources give an
#       unchanged key. Needs the jars (./mvnw package).
#
#   deploy/scripts/deploy-images.sh bump keys.txt <commit> [<pr>]          (CI, after publishing)
#       Merges <commit> into the deploy branch (its charts and values), then compares the keys with
#       deploy/helm/environments/<env>/images.yaml there. Each app whose key changed (or that has
#       none yet) gets the tag <commit>. Commits the file on its own, naming the commit, the PR and
#       the apps. A commit that the deployed one already contains (an older merge whose job
#       finished late) changes nothing: it would deploy old code.
#
#   deploy/scripts/deploy-images.sh rollback <app> [<tag>]                (a person, docs/deploy.md)
#       Puts back the app's previous tag (or <tag>) and keeps the content key of the build it
#       replaces, so later merges leave the app where it is until its content changes again: the
#       fix, or a revert of the bad PR on main.
#
# Both push to DEPLOY_BRANCH (deploy/k3s) for ENVIRONMENT (k3s), and retry if another push got
# there first. Argo CD refuses to read one repository at two revisions, which is why the charts
# reach the cluster through this branch rather than straight from main.
#
# Not covered by the key: an Ubuntu update applied by the image's apt-get upgrade step. An app picks
# it up at its next change; a new JRE base (the pinned digest in the Dockerfile) rolls every app.
set -euo pipefail
cd "$(dirname "$0")/../.."

APPS=(api-gateway auth-service account-service transfer-service onboarding-service
      notification-service momo-simulator ghipss-simulator)
BRANCH=${DEPLOY_BRANCH:-deploy/k3s}
ENVIRONMENT=${ENVIRONMENT:-k3s}
FILE=deploy/helm/environments/$ENVIRONMENT/images.yaml
WHO=(-c user.name="${GIT_AUTHOR_NAME:-$(git config user.name || echo paylink-ci)}"
     -c user.email="${GIT_AUTHOR_EMAIL:-$(git config user.email || echo paylink-ci@users.noreply.github.com)}")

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

declare -A TAG KEY
SOURCE=""

read_file() {
  local app
  SOURCE=$(sed -nE 's/^sourceCommit: "?([0-9a-f]{40})"?/\1/p' "$1" 2> /dev/null || true)
  for app in "${APPS[@]}"; do TAG[$app]=$(value "$1" imageTags "$app"); KEY[$app]=$(value "$1" contentKeys "$app"); done
}

write_file() {
  local app
  mkdir -p "$(dirname "$1")"
  { echo "# Written by deploy/scripts/deploy-images.sh (#129): by CI after publishing the images, or by"
    echo "# its rollback command. Argo CD reads it with the charts on this branch. Do not edit by hand."
    echo "# The newest commit of main deployed: an older one's late bump is ignored."
    echo "sourceCommit: \"$SOURCE\""
    echo "imageTags:"
    for app in "${APPS[@]}"; do echo "  $app: \"${TAG[$app]}\""; done
    echo "# Each app's content (its jar and the Dockerfile): CI changes a tag only when this changes."
    echo "contentKeys:"
    for app in "${APPS[@]}"; do echo "  $app: \"${KEY[$app]}\""; done; } > "$1"
}

# checkout [<start>]: a worktree of the deploy branch in $work, or of <start> if the branch is new.
checkout() {
  rm -rf "$work"
  if git fetch -q origin "$BRANCH" 2> /dev/null; then
    git worktree add -q --detach "$work" FETCH_HEAD
  elif [[ -n ${1:-} ]]; then
    git worktree add -q --detach "$work" "$1"
  else
    echo "No branch $BRANCH" >&2; exit 1
  fi
}

# push <subject>: pushes $work's HEAD; false if the branch moved meanwhile.
push() {
  if git -C "$work" push -q origin "HEAD:refs/heads/$BRANCH" 2> /dev/null; then echo "$1"; return 0; fi
  echo "Push refused: another push got there first; again" >&2
  git worktree remove --force "$work" > /dev/null 2>&1 || true
  return 1
}

bump() {
  local keys_file=$1 commit=$2 pr=${3:-} attempt
  [[ $commit =~ ^[0-9a-f]{40}$ ]] || { echo "Not a full commit id: $commit" >&2; exit 2; }
  git cat-file -e "$commit^{commit}" 2> /dev/null || { echo "$commit is not in this clone (fetch-depth 0?)" >&2; exit 2; }
  for attempt in 1 2 3 4 5; do
    checkout "$commit"
    read_file "$work/$FILE"
    if [[ -n $SOURCE && $SOURCE != "$commit" ]] && git merge-base --is-ancestor "$commit" "$SOURCE" 2> /dev/null; then
      echo "${commit:0:7} is older than what is deployed (${SOURCE:0:7}), which contains it: nothing to do"
      return 0
    fi
    # The charts and values of this commit. The tag file exists only on the deploy branch, so the
    # merge cannot conflict.
    local before after
    before=$(git -C "$work" rev-parse HEAD)
    git -C "$work" "${WHO[@]}" merge -q --no-ff --no-edit \
      -m "Merge ${commit:0:7}${pr:+ (#$pr)} into $BRANCH" "$commit" > /dev/null
    after=$(git -C "$work" rev-parse HEAD)

    local changed=() app key
    while read -r app key; do
      if [[ $key != "${KEY[$app]}" || -z ${TAG[$app]} ]]; then changed+=("$app"); TAG[$app]=$commit; fi
      KEY[$app]=$key
    done < "$keys_file"
    SOURCE=$commit
    write_file "$work/$FILE"
    git -C "$work" add "$FILE"
    if [[ $before == "$after" ]] && git -C "$work" diff --cached --quiet; then
      echo "Already deployed: nothing to do"; return 0
    fi
    local subject="Deploy ${commit:0:7}${pr:+ from #$pr}: ${changed[*]:-no app changed}"
    # The tag commit, separate from the merge, so the tags' history reads on its own.
    git -C "$work" "${WHO[@]}" commit -q -m "$subject" -m "Source: $commit${pr:+ (PR #$pr)}" \
      -m "Apps: ${changed[*]:-none}"
    push "$subject" && return 0
    sleep $(( attempt * 2 ))
  done
  echo "Could not push to $BRANCH" >&2; exit 1
}

rollback() {
  local app=$1 to=${2:-} attempt current c t
  [[ " ${APPS[*]} " == *" $app "* ]] || { echo "Unknown app: $app" >&2; exit 2; }
  for attempt in 1 2 3 4 5; do
    checkout
    read_file "$work/$FILE"
    current=${TAG[$app]}
    if [[ -z $to ]]; then
      # The newest tag before the current one, from the file's history on the branch.
      for c in $(git -C "$work" log --first-parent --format=%H -- "$FILE"); do
        t=$(git -C "$work" show "$c:$FILE" 2> /dev/null | awk -v k="  $app:" '/^imageTags:/{s=1;next} /^[^ ]/{s=0} s&&index($0,k)==1{v=substr($0,length(k)+1); gsub(/[ "]/,"",v); print v}')
        [[ -n $t && $t != "$current" ]] && { to=$t; break; }
      done
      [[ -n $to ]] || { echo "No earlier tag for $app" >&2; exit 1; }
    fi
    [[ $to != "$current" ]] || { echo "$app already runs ${to:0:7}"; return 0; }
    TAG[$app]=$to
    write_file "$work/$FILE"
    local subject="Roll back $app to ${to:0:7} (was ${current:0:7})"
    git -C "$work" add "$FILE"
    git -C "$work" "${WHO[@]}" commit -q -m "$subject" \
      -m "The content key stays the replaced build's: CI leaves $app here until its content changes."
    push "$subject" && return 0
    sleep $(( attempt * 2 ))
  done
  echo "Could not push to $BRANCH" >&2; exit 1
}

# Global, for the exit trap.
work=$(mktemp -d)
trap 'git worktree remove --force "$work" > /dev/null 2>&1 || true; rm -rf "$work"' EXIT

case ${1:-} in
  keys) keys ;;
  bump) [[ $# -ge 3 ]] || { echo "usage: $0 bump <keys file> <commit> [<pr>]" >&2; exit 2; }; bump "$2" "$3" "${4:-}" ;;
  rollback) [[ $# -ge 2 ]] || { echo "usage: $0 rollback <app> [<tag>]" >&2; exit 2; }; rollback "$2" "${3:-}" ;;
  *) sed -n '2,26p' "$0" | sed 's/^# \{0,1\}//' >&2; exit 2 ;;
esac
