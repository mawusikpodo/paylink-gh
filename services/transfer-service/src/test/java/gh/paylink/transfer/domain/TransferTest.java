package gh.paylink.transfer.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gh.paylink.common.ErrorCode;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TransferTest {

    private final UUID ama = UUID.randomUUID();
    private final UUID kofi = UUID.randomUUID();
    private final Transfer transfer = Transfer.walletToWallet(ama, kofi, new BigDecimal("50"), "Lunch");

    @Test
    void newTransferIsPendingGhsWithTwoDecimals() {
        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.PENDING);
        assertThat(transfer.getType()).isEqualTo(TransferType.WALLET);
        assertThat(transfer.getCurrency()).isEqualTo("GHS");
        assertThat(transfer.getAmount()).isEqualByComparingTo("50.00").hasScaleOf(2);
        assertThat(transfer.getDestination()).isEqualTo(kofi.toString());
    }

    @Test
    void walletTransferRunsToCompleted() {
        transfer.moveTo(TransferStatus.DEBITED);
        transfer.moveTo(TransferStatus.SENT);
        transfer.moveTo(TransferStatus.COMPLETED);
        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.COMPLETED);
        assertThat(transfer.getFailureReason()).isNull();
    }

    @Test
    void failingRecordsTheReason() {
        transfer.fail(ErrorCode.INSUFFICIENT_FUNDS);
        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.FAILED);
        assertThat(transfer.getFailureReason()).isEqualTo(ErrorCode.INSUFFICIENT_FUNDS);
    }

    @Test
    void skippingAStepIsRejected() {
        assertThatThrownBy(() -> transfer.moveTo(TransferStatus.COMPLETED))
                .isInstanceOf(IllegalTransitionException.class)
                .hasMessageContaining("PENDING to COMPLETED");
        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.PENDING);
    }

    @Test
    void aCompletedTransferCannotFail() {
        transfer.moveTo(TransferStatus.DEBITED);
        transfer.moveTo(TransferStatus.SENT);
        transfer.moveTo(TransferStatus.COMPLETED);
        assertThatThrownBy(() -> transfer.fail(ErrorCode.INTERNAL_ERROR)).isInstanceOf(IllegalTransitionException.class);
        assertThat(transfer.getFailureReason()).isNull();
    }

    @Test
    void failedNeedsAReason() {
        assertThatThrownBy(() -> transfer.moveTo(TransferStatus.FAILED)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void sameSourceAndDestinationIsRejected() {
        assertThatThrownBy(() -> Transfer.walletToWallet(ama, ama, BigDecimal.TEN, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void subPesewaAmountsAreRejected() {
        assertThatThrownBy(() -> Transfer.walletToWallet(ama, kofi, new BigDecimal("1.005"), null))
                .isInstanceOf(ArithmeticException.class);
    }
}
