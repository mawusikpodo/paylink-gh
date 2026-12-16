#!/usr/bin/env bash
# #149: how many Postgres connections each service holds and uses, sampled every 200 ms.
#
#   load/connections.sh start <out.csv> -- <command that runs psql as the superuser>
#   load/connections.sh stop <out.csv>
#   load/connections.sh summary <out.csv>
#
#   e.g. load/connections.sh start /tmp/c.csv -- docker exec -i paylink-postgres-1 psql -U paylink -d postgres
#        load/connections.sh start /tmp/c.csv -- kubectl -n paylink exec -i postgres-0 -- psql -U paylink -d postgres
#
# Per sample and database: connections open, and busy (any state but idle). A connection inside a
# transaction counts as busy between statements too ("idle in transaction"), so busy is what the
# pool has lent out, near enough. One psql runs the whole time (\watch), so sampling adds one
# connection and no process per sample.
set -euo pipefail

case ${1:-} in
  start)
    out=$2; shift 2; [[ ${1:-} == -- ]] && shift
    cat > "$out.sql" <<'SQL'
\pset format unaligned
\pset tuples_only on
\pset fieldsep ','
SELECT extract(epoch FROM clock_timestamp())::numeric(16,1), coalesce(datname, '-'), count(*),
       count(*) FILTER (WHERE state <> 'idle'),
       (SELECT count(*) FROM pg_stat_activity), current_setting('max_connections')
  FROM pg_stat_activity WHERE backend_type = 'client backend' AND pid <> pg_backend_pid()
 GROUP BY 2 ORDER BY 2 \watch 0.2
SQL
    # Its own process group, so `stop` ends the psql and the kubectl or docker running it.
    setsid "$@" < "$out.sql" > "$out" 2> /dev/null &
    echo $! > "$out.pid" ;;
  stop)
    [[ -f $2.pid ]] || { echo "No sampler for $2" >&2; exit 1; }
    kill -- "-$(cat "$2.pid")" 2> /dev/null || true
    rm -f "$2.pid" "$2.sql" ;;
  summary)
    # epoch,db,open,busy,all backends,max_connections
    awk -F, 'NF == 6 {
        db[$2]; if ($3 > open[$2]) open[$2] = $3; if ($4 > busy[$2]) busy[$2] = $4
        n[$2]++; hist[$2 "," $4]++
        if ($5 > peak) peak = $5; max = $6; t[$1]
      }
      END {
        printf "%-16s %8s %9s %9s %9s\n", "database", "open max", "busy max", "busy p99", "busy p50"
        for (d in db) {
          c = 0; p99 = p50 = -1
          for (b = 0; b <= busy[d]; b++) {
            c += hist[d "," b]
            if (p50 < 0 && c >= n[d] * 0.5) p50 = b
            if (p99 < 0 && c >= n[d] * 0.99) p99 = b
          }
          printf "%-16s %8d %9d %9d %9d\n", d, open[d], busy[d], p99, p50
        }
        printf "samples: %d; all backends at peak: %d of max_connections %d\n", length(t), peak, max
      }' "$2" | { read -r h; echo "$h"; rows=$(cat); grep -v '^samples' <<< "$rows" | sort; grep '^samples' <<< "$rows"; } ;;
  *) sed -n '2,14p' "$0" | sed 's/^# \{0,1\}//' >&2; exit 2 ;;
esac
