#!/bin/sh
# One login role per service, with CONNECT on its own database only (#130,
# docs/design/cluster-hardening.md). Runs beside Postgres, as the superuser over the pod's own
# socket, once a minute:
# - a rotated password (the Secret's files change in place) is applied without a restart;
# - the tables a new migration makes move to the service's role, and audit_log back to the
#   superuser.
# ROLES: "role=database ..."; each role's password is the file of its name in $PASSWORDS.
set -u
PASSWORDS=/etc/paylink/db-users
SOCKET=/var/run/postgresql
log() { echo "[$(date -u +%H:%M:%S)] $*"; }
psql_su() { psql -X -q -v ON_ERROR_STOP=1 -h "$SOCKET" -U "$POSTGRES_USER" "$@"; }
# The statements a check file returns, run and logged; nothing when all is in place.
apply() {
  db=$1; shift
  stmts=$(psql_su -d "$db" -At -v su="$POSTGRES_USER" "$@") || return 1
  [ -n "$stmts" ] || return 0
  printf '%s\n' "$stmts" | sed 's/$/;/' | psql_su -d "$db" || return 1
  printf '%s\n' "$stmts" | sed "s/^/$db: /"
}

applied=
while :; do
  if pg_isready -q -h "$SOCKET" -d postgres; then
    sum=$(cat "$PASSWORDS"/* 2> /dev/null | sha256sum)
    ok=yes
    for pair in $ROLES; do
      role=${pair%%=*} db=${pair#*=}
      if [ ! -s "$PASSWORDS/$role" ]; then log "No password for $role: not created"; ok=; continue; fi
      done_=$(apply postgres -v role="$role" -v db="$db" -f /scripts/role.sql) || { ok=; continue; }
      [ -z "$done_" ] || printf '%s\n' "$done_"
      # A new role, or new passwords: (re)set it. Through the environment, never a command line.
      case "$done_" in *"CREATE ROLE"*) new=yes ;; *) new= ;; esac
      if [ "$sum" != "$applied" ] || [ -n "$new" ]; then
        (ROLE_PASSWORD=$(cat "$PASSWORDS/$role"); export ROLE_PASSWORD
         exec psql -X -q -v ON_ERROR_STOP=1 -h "$SOCKET" -U "$POSTGRES_USER" -d postgres -v role="$role" \
           -f /scripts/password.sql) || { ok=; continue; }
      fi
      apply "$db" -v role="$role" -f /scripts/objects.sql || ok=
    done
    if [ "$sum" != "$applied" ] && [ -n "$ok" ]; then
      applied=$sum
      log "Roles and passwords in place: $ROLES"
    fi
  fi
  sleep "${INTERVAL:-60}"
done
