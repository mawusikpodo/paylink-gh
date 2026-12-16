#!/bin/sh
# A restore, part 2 (#126): for each database in RESTORE_DBS ("all" or names), check the dump's
# sha256 against the MANIFEST, pg_restore it, recompute its fingerprint and compare with the one
# taken at backup time, and for account_db check the books balance.
# RESTORE_MODE=drill (the default) restores into <db>_restore and drops it afterwards, beside the
# live database. RESTORE_MODE=replace drops and recreates the live database: only with the apps
# stopped (docs/runbooks/restore.md).
set -eu
i=0
until pg_isready -q -d postgres; do
  i=$((i + 1)); [ $i -lt 60 ] || { echo "Postgres is not reachable" >&2; exit 1; }
  sleep 2
done
stamp=$(cat /restore/STAMP)
mode=${RESTORE_MODE:-drill}
dbs=$RESTORE_DBS
[ "$dbs" = all ] && dbs=$(cut -d' ' -f1 /restore/MANIFEST)
echo "Restoring $stamp ($mode): $dbs"
total_start=$(date +%s); failed=0
for db in $dbs; do
  line=$(grep "^$db " /restore/MANIFEST) || { echo "$db: not in this backup" >&2; failed=1; continue; }
  expected=$(echo "$line" | cut -d' ' -f2)
  actual=$(sha256sum "/restore/$db.dump" | cut -d' ' -f1)
  [ "$expected" = "$actual" ] || { echo "$db: sha256 does not match the MANIFEST" >&2; failed=1; continue; }
  if [ "$mode" = replace ]; then target=$db; else target=${db}_restore; fi
  start=$(date +%s)
  dropdb --if-exists --force "$target"
  createdb "$target"
  pg_restore --dbname="$target" --no-owner --exit-on-error --jobs=2 "/restore/$db.dump"
  secs=$(( $(date +%s) - start ))
  PGDATABASE=$target psql -X -q -At -v ON_ERROR_STOP=1 -v logical_db="$db" -f /scripts/fingerprint.sql > "/tmp/$db.fingerprint"
  if diff -u "/restore/$db.fingerprint" "/tmp/$db.fingerprint" > "/tmp/$db.diff"; then
    result="fingerprint matches ($(grep -c '^rows ' "/tmp/$db.fingerprint") tables"
    if [ "$db" = account_db ]; then
      result="$result, $(cut -d'|' -f2 /tmp/account_db.fingerprint | tail -1) balances"
      PGDATABASE=$target psql -X -q -At -v ON_ERROR_STOP=1 -f /scripts/ledger-checks.sql > /tmp/ledger
      if grep -qv '|0$' /tmp/ledger; then echo "$db: THE BOOKS DO NOT BALANCE:"; cat /tmp/ledger; failed=1
      else result="$result; ledger checks pass: $(wc -l < /tmp/ledger)/3"; fi
    fi
    echo "$db: restored in ${secs}s, $result)"
  else
    echo "$db: restored in ${secs}s, FINGERPRINT DIFFERS:"; cat "/tmp/$db.diff"; failed=1
  fi
  [ "$mode" = drill ] && [ "${RESTORE_KEEP:-false}" != true ] && dropdb --force "$target"
done
echo "Total restore time: $(( $(date +%s) - total_start ))s"
[ $failed = 0 ] && echo "RESTORE OK" || { echo "RESTORE FAILED"; exit 1; }
