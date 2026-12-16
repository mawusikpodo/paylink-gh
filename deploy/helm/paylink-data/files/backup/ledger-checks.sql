-- account_db's books must balance (#126). Each line is "check|count of failures": all must be 0.
SELECT 'balance differs from credits minus debits|' || count(*)
FROM account a
LEFT JOIN (SELECT account_id, sum(CASE direction WHEN 'CREDIT' THEN amount ELSE -amount END) AS net
           FROM ledger_entry GROUP BY account_id) l ON l.account_id = a.id
WHERE a.available_balance <> coalesce(l.net, 0);
SELECT 'balance differs from the last entry''s balance_after|' || count(*)
FROM account a
-- One pass over the ledger (a sort), not a lookup per account: ledger_entry has no index on account_id.
JOIN (SELECT DISTINCT ON (account_id) account_id, balance_after
      FROM ledger_entry ORDER BY account_id, id DESC) last ON last.account_id = a.id
WHERE a.available_balance <> last.balance_after;
-- Double entry: every debit has its credit, so all balances together are zero.
SELECT 'balances do not sum to zero|' || CASE WHEN coalesce(sum(available_balance), 0) = 0 THEN 0 ELSE 1 END
FROM account;
