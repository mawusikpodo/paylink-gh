#!/usr/bin/env bash
# Writes Redis's ACL file from deploy/redis/users.acl.template (#147).
#
#   deploy/redis/render-acl.sh <dir>
#
# <dir> holds one file per Redis user, named after it (gateway, auth-service), with its password and
# no newline: the Secret made from the same file gives the app exactly those bytes.
# Writes <dir>/users.acl: the template's user lines, each password replaced by its SHA-256, so the
# file holds no password. Redis refuses comments in an ACL file, so they are left out.
set -euo pipefail
template=$(dirname "$0")/users.acl.template
dir=${1:?usage: $0 <dir>}
args=()
for user in $(grep -o '{{[a-z-]*}}' "$template" | tr -d '{}' | sort -u); do
  [[ -s $dir/$user ]] || { echo "No password for Redis user $user in $dir/$user" >&2; exit 1; }
  [[ $(wc -l < "$dir/$user") == 0 ]] \
    || { echo "$dir/$user ends with a newline, which the app would send as part of the password" >&2; exit 1; }
  args+=(-e "s/{{$user}}/$(sha256sum < "$dir/$user" | cut -d' ' -f1)/")
done
grep '^user ' "$template" | sed "${args[@]}" > "$dir/users.acl"
