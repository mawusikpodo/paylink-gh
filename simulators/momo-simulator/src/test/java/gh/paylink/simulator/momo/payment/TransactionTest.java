package gh.paylink.simulator.momo.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TransactionTest {

    private static Transaction transaction(Kind kind, String msisdn, String amount) {
        return new Transaction(UUID.randomUUID(), "transfer-service", kind, "ref-1", msisdn, new BigDecimal(amount),
                "GHS", null, Status.PENDING, null, Instant.EPOCH, Instant.EPOCH, null, CallbackStatus.NOT_DUE, 0,
                null, false, 0);
    }

    @Test
    void theSameRequestIgnoresScaleAndNote() {
        Transaction first = transaction(Kind.DISBURSEMENT, "+233241234567", "150.00");

        assertThat(first.sameRequestAs(transaction(Kind.DISBURSEMENT, "+233241234567", "150"))).isTrue();
        assertThat(first.sameRequestAs(transaction(Kind.DISBURSEMENT, "+233241234567", "150.01"))).isFalse();
        assertThat(first.sameRequestAs(transaction(Kind.DISBURSEMENT, "+233201234567", "150.00"))).isFalse();
        assertThat(first.sameRequestAs(transaction(Kind.COLLECTION, "+233241234567", "150.00"))).isFalse();
    }

    @Test
    void logsSeeAMaskedNumber() {
        assertThat(transaction(Kind.DISBURSEMENT, "+233241234567", "1").maskedMsisdn()).isEqualTo("+23324***4567");
    }
}
