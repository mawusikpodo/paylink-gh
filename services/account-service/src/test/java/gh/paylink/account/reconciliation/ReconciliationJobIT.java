package gh.paylink.account.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.account.IntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

class ReconciliationJobIT extends IntegrationTest {

    @Autowired
    private ReconciliationJob job;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void findsAnAccountWhoseCachedBalanceDriftedFromTheLedger() {
        UUID wallet = newWallet("80.00");
        // Simulate a bug that updated the cache without a ledger entry.
        jdbc.sql("UPDATE account SET available_balance = 95.00 WHERE id = ?").param(wallet).update();
        try {
            assertThat(job.reconcile())
                    .singleElement()
                    .satisfies(m -> {
                        assertThat(m.accountId()).isEqualTo(wallet);
                        assertThat(m.cachedBalance()).isEqualByComparingTo("95.00");
                        assertThat(m.ledgerBalance()).isEqualByComparingTo("80.00");
                    });
        } finally {
            jdbc.sql("UPDATE account SET available_balance = 80.00 WHERE id = ?").param(wallet).update();
        }
        assertThat(job.reconcile()).isEmpty();
    }

    @Test
    void allBalancesSumToZero() {
        newWallet("12.34");
        // Double entry: every credit has a matching debit, so the books always balance.
        assertThat(jdbc.sql("SELECT SUM(available_balance) FROM account").query(java.math.BigDecimal.class).single())
                .isEqualByComparingTo("0");
    }
}
