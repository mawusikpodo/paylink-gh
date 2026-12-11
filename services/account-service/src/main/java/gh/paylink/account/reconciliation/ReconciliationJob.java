package gh.paylink.account.reconciliation;

import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Nightly check that every cached {@code available_balance} equals credits minus debits in the
 * ledger. A mismatch means a bug, so it is logged at ERROR for an alert to pick up (Phase 6);
 * the job never "fixes" balances by itself.
 */
@Component
public class ReconciliationJob {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationJob.class);

    private static final String MISMATCHES = """
            SELECT a.id, a.available_balance, l.ledger_balance
            FROM account a
            LEFT JOIN (
                SELECT account_id,
                       SUM(CASE direction WHEN 'CREDIT' THEN amount ELSE -amount END) AS ledger_balance
                FROM ledger_entry
                GROUP BY account_id
            ) l ON l.account_id = a.id
            WHERE a.available_balance <> COALESCE(l.ledger_balance, 0)
            ORDER BY a.id
            """;

    private final JdbcClient jdbc;

    public ReconciliationJob(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Scheduled(cron = "${paylink.reconciliation.cron}", zone = "${paylink.reconciliation.zone}")
    public void runNightly() {
        reconcile();
    }

    /** Runs one check and returns every account that disagrees with its ledger. */
    public List<BalanceMismatch> reconcile() {
        // One statement, so it reads a single consistent snapshot even while postings run.
        List<BalanceMismatch> mismatches = jdbc.sql(MISMATCHES)
                .query((rs, row) -> new BalanceMismatch(
                        rs.getObject("id", UUID.class),
                        rs.getBigDecimal("available_balance"),
                        rs.getBigDecimal("ledger_balance") == null
                                ? java.math.BigDecimal.ZERO.setScale(2)
                                : rs.getBigDecimal("ledger_balance")))
                .list();
        mismatches.forEach(m -> log.error("Balance mismatch on account {}: cached {} but ledger says {}",
                m.accountId(), m.cachedBalance(), m.ledgerBalance()));
        log.info("Reconciliation finished: {} mismatched account(s)", mismatches.size());
        return mismatches;
    }
}
