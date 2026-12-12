-- #53, #54: money on its way out through a rail. A rail transfer debits the wallet into its rail's
-- clearing account; a failed payout is reversed back out of it. See docs/design/phase3-rails.md.
-- System accounts may go negative (V2).
INSERT INTO account (id, customer_id, type, name, currency, status, available_balance) VALUES
    ('00000000-0000-0000-0000-000000000002', NULL, 'SYSTEM', 'MOMO_CLEARING', 'GHS', 'ACTIVE', 0),
    ('00000000-0000-0000-0000-000000000003', NULL, 'SYSTEM', 'GHIPSS_CLEARING', 'GHS', 'ACTIVE', 0);
