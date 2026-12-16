-- A database's fingerprint (#126): exact row counts per table and, for account_db, every balance.
-- The backup records it inside pg_dump's own snapshot; a restore recomputes it and must match.
-- psql variable: logical_db, the database's real name (a restore runs it on <db>_restore).
SELECT format('SELECT %L || ''|'' || count(*) FROM %I.%I', 'rows ' || schemaname || '.' || relname, schemaname, relname)
FROM pg_stat_user_tables ORDER BY schemaname, relname
\gexec
SELECT :'logical_db' = 'account_db' AS is_account_db \gset
\if :is_account_db
SELECT 'balances|' || count(*) || '|' || coalesce(sum(available_balance), 0) || '|'
       || md5(coalesce(string_agg(id::text || '=' || available_balance, ',' ORDER BY id), ''))
FROM account;
\endif
