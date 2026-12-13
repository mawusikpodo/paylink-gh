package gh.paylink.transfer.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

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

    // #56: every status change leaves an event for the outbox.

    @Test
    void creationAndEveryStatusChangeRecordAnEventInOrder() {
        transfer.moveTo(TransferStatus.DEBITED);
        transfer.moveTo(TransferStatus.SENT);
        transfer.moveTo(TransferStatus.COMPLETED);

        assertThat(transfer.domainEvents())
                .extracting(TransferStatusChanged::previousStatus, TransferStatusChanged::status)
                .containsExactly(
                        tuple(null, TransferStatus.PENDING),
                        tuple(TransferStatus.PENDING, TransferStatus.DEBITED),
                        tuple(TransferStatus.DEBITED, TransferStatus.SENT),
                        tuple(TransferStatus.SENT, TransferStatus.COMPLETED));
        assertThat(transfer.domainEvents()).allSatisfy(event -> {
            assertThat(event.transferId()).isEqualTo(transfer.getId());
            assertThat(event.type()).isEqualTo(TransferType.WALLET);
            assertThat(event.sourceAccountId()).isEqualTo(ama);
            assertThat(event.destinationAccountId()).isEqualTo(kofi);
            assertThat(event.amount()).isEqualByComparingTo("50.00");
            assertThat(event.currency()).isEqualTo("GHS");
        });
        assertThat(transfer.domainEvents()).extracting(TransferStatusChanged::eventId).doesNotHaveDuplicates();
        assertThat(transfer.domainEvents().stream().toList().getLast().occurredAt()).isEqualTo(transfer.getUpdatedAt());
    }

    @Test
    void publishedEventsAreClearedSoNoneIsStoredTwice() {
        transfer.clearDomainEvents();
        transfer.fail(ErrorCode.INSUFFICIENT_FUNDS);

        assertThat(transfer.domainEvents())
                .extracting(TransferStatusChanged::previousStatus, TransferStatusChanged::status)
                .containsExactly(tuple(TransferStatus.PENDING, TransferStatus.FAILED));
    }

    @Test
    void aRefusedTransitionRecordsNothing() {
        transfer.clearDomainEvents();

        assertThatThrownBy(() -> transfer.moveTo(TransferStatus.COMPLETED)).isInstanceOf(IllegalTransitionException.class);
        assertThat(transfer.domainEvents()).isEmpty();
    }

    @Test
    void aRailResultBeforeTheSendReplyRecordsBothSteps() {
        Transfer momo = Transfer.toMomo(ama, "+233241234567", new BigDecimal("30.00"), null);
        momo.moveTo(TransferStatus.DEBITED);
        momo.clearDomainEvents();

        momo.completeOnRail("123");

        assertThat(momo.domainEvents()).extracting(TransferStatusChanged::status)
                .containsExactly(TransferStatus.SENT, TransferStatus.COMPLETED);
        assertThat(momo.domainEvents()).allSatisfy(e -> assertThat(e.destinationAccountId())
                .as("a phone number is never in an event").isNull());
    }

    // #58: a flag marks a transfer for an admin without changing it.

    @Test
    void flaggingKeepsTheStatusRecordsNoEventAndKeepsTheFirstReason() {
        transfer.moveTo(TransferStatus.DEBITED);
        transfer.clearDomainEvents();
        java.time.Instant at = java.time.Instant.parse("2026-12-13T12:00:00Z");

        transfer.flag("UNKNOWN_TO_RAIL", at);
        transfer.flag("NO_RAIL_RESULT", at.plusSeconds(60));

        assertThat(transfer.isFlagged()).isTrue();
        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.DEBITED);
        assertThat(transfer.getFlagReason()).isEqualTo("UNKNOWN_TO_RAIL");
        assertThat(transfer.getFlaggedAt()).isEqualTo(at);
        assertThat(transfer.domainEvents()).isEmpty();
    }

    @Test
    void aFinishedTransferIsNotFlagged() {
        transfer.fail(ErrorCode.INSUFFICIENT_FUNDS);

        assertThatThrownBy(() -> transfer.flag("UNKNOWN_TO_RAIL", java.time.Instant.now()))
                .isInstanceOf(IllegalStateException.class);
        assertThat(transfer.isFlagged()).isFalse();
    }
}
