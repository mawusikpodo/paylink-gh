#!/bin/sh
# The nightly backup, part 1 (#126): pg_dump every application database into /backup/<stamp>/,
# each with its fingerprint, plus a MANIFEST (sha256, bytes, seconds). Runs in the postgres image;
# part 2 (upload.sh) encrypts and uploads the folder.
set -eu
# A new pod's first connections can be refused until the NetworkPolicy controller has added its
# address (a second or two), and Postgres may be restarting: wait for it, up to 2 minutes.
i=0
until pg_isready -q -d postgres; do
  i=$((i + 1)); [ $i -lt 60 ] || { echo "Postgres is not reachable" >&2; exit 1; }
  sleep 2
done
stamp=$(date -u +%Y%m%dT%H%M%SZ)
out=/backup/$stamp
mkdir -p "$out"
dbs=$(psql -d postgres -AtX -c "SELECT datname FROM pg_database
        WHERE datallowconn AND NOT datistemplate AND datname <> 'postgres' AND datname NOT LIKE '%\_restore'
        ORDER BY 1")
echo "Backup $stamp: $(echo $dbs | wc -w) databases from $(psql -d postgres -AtX -c 'SHOW server_version')"
for db in $dbs; do
  start=$(date +%s)
  PGDATABASE=$db PAYLINK_DUMP_FILE=$out/$db.dump \
    psql -X -q -At -v ON_ERROR_STOP=1 -v logical_db="$db" -f /scripts/dump-one.sql > "$out/$db.fingerprint"
  # psql does not fail when a \! command does: check the dump is whole.
  pg_restore --list "$out/$db.dump" > /dev/null
  secs=$(( $(date +%s) - start ))
  echo "$db $(sha256sum "$out/$db.dump" | cut -d' ' -f1) $(wc -c < "$out/$db.dump") $secs" >> "$out/MANIFEST"
  echo "  $db: $(wc -c < "$out/$db.dump") bytes in ${secs}s"
done
echo "$stamp" > /backup/STAMP
