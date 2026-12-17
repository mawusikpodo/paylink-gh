# Database migrations that build an index

Every schema change is a Flyway migration that runs when the service starts (CLAUDE.md). Most run in
a transaction and either apply or don't. An index on a large, busy table is different: it is built
`CONCURRENTLY` so writes carry on, and that runs outside a transaction. This page is for those.
The first one is account-service's `V5__ledger_history_index.sql` (#145).

## Writing one

- `CREATE INDEX CONCURRENTLY`, never a plain `CREATE INDEX`, on a table the service writes to while
  it runs (`ledger_entry`, `transfer`, ...). A plain build blocks every insert for the whole build:
  on 2 million ledger entries, 0.98 s with every posting waiting.
- Only `CONCURRENTLY` statements in that migration file: Flyway runs a file without a transaction
  when all of its statements need that, and refuses to mix the two kinds.
- Start with `DROP INDEX CONCURRENTLY IF EXISTS <name>;`, so the migration can run again after a
  failure (below).
- The service needs `spring.flyway.postgresql.transactional-lock: false`. Otherwise Flyway holds its
  lock in an open transaction, the build waits for that transaction to end, and the service never
  starts: `pg_stat_activity` shows the `CREATE INDEX` waiting on `virtualxid` next to an
  `idle in transaction` session. account-service has it; add it to any other service first.
- Measure it at volume before merging: build time, index size, and the slowest write during the
  build (`docs/design/phase5-delivery.md`, #145, has the commands' shape).

## When one fails

A failed concurrent build (the pod killed mid-build, a deadlock, out of disk) leaves an index
marked invalid, and Flyway records the migration as failed. The service then refuses to start
("Detected failed migration").

1. See what is left:
   ```bash
   kubectl -n paylink exec postgres-0 -- sh -c 'psql -U "$POSTGRES_USER" -d account_db -c "
     SELECT c.relname, i.indisvalid FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid
     WHERE NOT i.indisvalid"'
   ```
2. Remove Flyway's failed record so the migration runs again. Either run `flyway repair` against the
   database, or delete the failed row:
   `DELETE FROM flyway_schema_history WHERE success = false;`
3. Restart the service. The migration drops the invalid index and builds it again.

An invalid index costs writes (it is kept up to date) but is never used for reads: don't leave one.
