-- #58: reconciliation of stuck transfers. A transfer the job cannot settle on its own (the rail does
-- not know it, or has given no result for too long) is flagged for an admin; it keeps its status.
ALTER TABLE transfer
    ADD COLUMN flagged_at  TIMESTAMPTZ,
    ADD COLUMN flag_reason VARCHAR(40);

-- The job looks for unfinished, unflagged transfers by status and age.
CREATE INDEX transfer_unfinished_ix ON transfer (status, updated_at)
    WHERE status IN ('PENDING', 'DEBITED', 'SENT') AND flagged_at IS NULL;
-- Admins list the flagged ones.
CREATE INDEX transfer_flagged_ix ON transfer (flagged_at) WHERE flagged_at IS NOT NULL;
