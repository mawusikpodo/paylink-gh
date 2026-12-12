-- #53: what a rail says about a transfer. rail_reference is the rail's own id for the payout (MoMo's
-- financialTransactionId); rail_reason why the rail failed it, for a REVERSED transfer.
ALTER TABLE transfer
    ADD COLUMN rail_reference VARCHAR(64),
    ADD COLUMN rail_reason    VARCHAR(40);
