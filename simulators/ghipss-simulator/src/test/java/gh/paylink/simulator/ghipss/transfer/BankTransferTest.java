package gh.paylink.simulator.ghipss.transfer;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BankTransferTest {

    private static BankTransfer transfer(String bank, String account, String amount, String narration) {
        return new BankTransfer(UUID.randomUUID(), "transfer-service", "ref-1", bank, account, new BigDecimal(amount),
                "GHS", narration, TransferStatus.PROCESSING, null, Instant.EPOCH, Instant.EPOCH, null);
    }

    @Test
    void theSameRequestIgnoresScaleAndNarration() {
        BankTransfer first = transfer("300302", "2020000000014", "40.00", "School fees");

        assertThat(first.sameRequestAs(transfer("300302", "2020000000014", "40", "Fees"))).isTrue();
        assertThat(first.sameRequestAs(transfer("300302", "2020000000014", "40.01", "School fees"))).isFalse();
        assertThat(first.sameRequestAs(transfer("300302", "2020000000022", "40.00", "School fees"))).isFalse();
        assertThat(first.sameRequestAs(transfer("300303", "2020000000014", "40.00", "School fees"))).isFalse();
    }
}
