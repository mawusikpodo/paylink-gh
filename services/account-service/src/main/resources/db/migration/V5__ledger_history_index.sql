-- #145: a wallet's history (GET /accounts/{id}/entries) finds its entries through this index, in
-- the order the page shows them, newest first, instead of reading the whole ledger. The page's
-- count query uses it too. V1 left it out on purpose until the cost could be measured (Phase 1's
-- design note); at 2 million entries a page's two queries were two full scans.
--
-- CONCURRENTLY: transfers keep posting while it is built. A plain CREATE INDEX would block every
-- write to ledger_entry for the length of the build, and during a rollout the old pod still posts.
-- Flyway runs these statements outside a transaction (PostgreSQL refuses CONCURRENTLY inside one).
--
-- A concurrent build that fails part-way leaves an INVALID index of the same name behind. Dropping
-- it first makes the migration safe to run again (docs/runbooks/migrations.md).
DROP INDEX CONCURRENTLY IF EXISTS ledger_entry_account_history_idx;
CREATE INDEX CONCURRENTLY ledger_entry_account_history_idx
    ON ledger_entry (account_id, created_at DESC, id DESC);
