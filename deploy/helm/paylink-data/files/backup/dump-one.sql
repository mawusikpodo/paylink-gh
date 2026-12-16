-- One database's dump and fingerprint, in one snapshot (#126). dump.sh runs it with PGDATABASE and
-- PAYLINK_DUMP_FILE set. pg_dump joins this transaction's exported snapshot, so the fingerprint
-- describes exactly the data in the dump, however busy the database is.
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SELECT pg_export_snapshot() AS snapshot \gset
\setenv PAYLINK_SNAPSHOT :snapshot
\! pg_dump --format=custom --compress=6 --snapshot="$PAYLINK_SNAPSHOT" --file="$PAYLINK_DUMP_FILE"
\i /scripts/fingerprint.sql
COMMIT;
