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

    @Test
    void aMomoTransferGoesToAGhanaNumber() {
        Transfer transfer = Transfer.toMomo(UUID.randomUUID(), "+233241234567", new BigDecimal("12.5"), null);

        assertThat(transfer.getType()).isEqualTo(TransferType.MOMO);
        assertThat(transfer.getDestination()).isEqualTo("+233241234567");
        assertThatThrownBy(() -> Transfer.toMomo(UUID.randomUUID(), "0241234567", BigDecimal.ONE, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theRailsAnswerMovesASentTransferOn() {
        Transfer paid = debitedMomo();
        paid.sentToRail("rail-1");
        paid.completeOnRail("rail-1");
        assertThat(paid.getStatus()).isEqualTo(TransferStatus.COMPLETED);
        assertThat(paid.getRailReference()).isEqualTo("rail-1");

        Transfer failed = debitedMomo();
        failed.sentToRail("rail-2");
        failed.reverse("PAYEE_NOT_FOUND");
        assertThat(failed.getStatus()).isEqualTo(TransferStatus.REVERSED);
        assertThat(failed.getRailReason()).isEqualTo("PAYEE_NOT_FOUND");
        assertThat(failed.getFailureReason()).isNull();
    }

    @Test
    void aResultBeforeTheSendsReplyPassesThroughSent() {
        Transfer transfer = debitedMomo();

        transfer.completeOnRail("rail-3");

        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.COMPLETED);
        assertThat(transfer.getRailReference()).isEqualTo("rail-3");
    }

    @Test
    void aFinishedPayoutCannotChangeAgain() {
        Transfer transfer = debitedMomo();
        transfer.reverse("REFUSED");

        assertThatThrownBy(() -> transfer.completeOnRail("rail-4")).isInstanceOf(IllegalTransitionException.class);
        assertThatThrownBy(() -> transfer.sentToRail("rail-4")).isInstanceOf(IllegalTransitionException.class);
    }

    private static Transfer debitedMomo() {
        Transfer transfer = Transfer.toMomo(UUID.randomUUID(), "+233241234567", BigDecimal.TEN, null);
        transfer.moveTo(TransferStatus.DEBITED);
        return transfer;
    }
}
