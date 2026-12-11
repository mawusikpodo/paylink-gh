-- System accounts may go negative. FUNDING is where test money comes from until the MoMo
-- top-up flow arrives in Phase 3.
INSERT INTO account (id, customer_id, type, name, currency, status, available_balance)
VALUES ('00000000-0000-0000-0000-000000000001', NULL, 'SYSTEM', 'FUNDING', 'GHS', 'ACTIVE', 0);
