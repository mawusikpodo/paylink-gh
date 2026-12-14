-- #59: what one load run did, read from transfer_db after every transfer has settled.
-- An intent is one transfer the script meant to make; the narration "load <intent>" ties every transfer
-- the server created for it (more than one when a retry was not recognised as a retry).
-- psql -v run=<run id> -f load/measure.sql
\pset footer off
WITH run_transfer AS (
    SELECT split_part(narration, ' ', 2) AS intent, type, status
    FROM transfer
    WHERE narration LIKE 'load ' || :'run' || '-%'
), per_intent AS (
    SELECT intent,
           min(type) AS type,
           count(*) AS transfers,
           -- Money that left the wallet and stayed gone (or is still on its way).
           count(*) FILTER (WHERE status IN ('COMPLETED', 'SENT', 'DEBITED', 'PENDING')) AS kept_debits,
           bool_or(status = 'COMPLETED') AS completed
    FROM run_transfer
    GROUP BY intent
)
SELECT coalesce(type, 'ALL') AS type,
       count(*) AS intents_with_a_transfer,
       sum(transfers) AS transfers,
       count(*) FILTER (WHERE completed) AS intents_completed,
       sum(greatest(kept_debits - 1, 0)) AS duplicate_debits,
       count(*) FILTER (WHERE kept_debits > 1) AS intents_debited_more_than_once
FROM per_intent
GROUP BY ROLLUP (type)
ORDER BY type NULLS LAST;

SELECT type, status, count(*) AS transfers, count(*) FILTER (WHERE flagged_at IS NOT NULL) AS flagged
FROM transfer
WHERE narration LIKE 'load ' || :'run' || '-%'
GROUP BY type, status
ORDER BY type, status;
