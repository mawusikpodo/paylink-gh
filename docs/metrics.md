# Metrics log

Record a "before" number before each improvement and an "after" number when it is done.
Keep the raw evidence (k6 reports, JaCoCo HTML, scan output, postmortems) in the repo or
attached to the GitHub Release, and link it here. Each row becomes one CV bullet.

| Metric | Phase | Before | After | Date | Evidence |
| --- | --- | --- | --- | --- | --- |
| Balance drift after 100 parallel transfers (GHS) / negative wallets | 1 | n/a (new system) | 0.00 / 0 | 2026-12-11 | `PostingServiceIT` (100 random transfers across 10 wallets; 100 between the same two wallets), `TransferServiceIT` (100 end to end through both services), CI |
| Services where one transfer's correlation ID appears in the logs | 2 | n/a (no gateway, no IDs) | 3 of 3 (gateway, transfer-service, account-service) | 2026-12-11 | `Phase2GateIT` (one transfer through the gateway, every service's JSON logs parsed), CI |
| Failed transfers under injected faults (%) | 3 | | | | |
| Duplicate debits under retries | 3 | | | | |
| Line coverage (%) | 4 | | | | |
| Escaped defects per release | 4 | | | | |
| High/critical vulnerabilities open | 4 | | | | |
| Releases per week / rollbacks | 5 | | | | |
| Change failure rate (%) | 5 | | | | |
| Mean time to recovery (min) | 6 | | | | |
| History API p95 latency (ms) | 7 | | | | |
| Cache hit ratio (%) | 7 | | | | |
| Real users / weekly active users | 10 | | | | |
| Sprint items delivered on time (%) | All | | | | |
