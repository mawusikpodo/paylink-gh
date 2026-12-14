package gh.paylink.transfer.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import gh.paylink.common.ErrorCode;
import gh.paylink.transfer.client.AccountClient;
import gh.paylink.transfer.client.AccountServiceUnavailableException;
import gh.paylink.transfer.client.PostingNotSentException;
import gh.paylink.transfer.client.PostingRejectedException;
import gh.paylink.transfer.client.PostingRequest;
import gh.paylink.transfer.domain.Transfer;
import gh.paylink.transfer.domain.TransferRepository;
import gh.paylink.transfer.domain.TransferStatus;
import gh.paylink.transfer.idempotency.IdempotencyKeys;
import gh.paylink.transfer.idempotency.IdempotentRequest;
import gh.paylink.transfer.idempotency.KeyInProgressException;
import gh.paylink.transfer.rail.RailRejectedException;
import gh.paylink.transfer.rail.RailUnavailableException;
import gh.paylink.transfer.rail.ghipss.GhipssClient;
import gh.paylink.transfer.rail.ghipss.GhipssProperties;
import gh.paylink.transfer.rail.momo.MomoCallback;
import gh.paylink.transfer.rail.momo.MomoClient;
import gh.paylink.transfer.rail.momo.MomoProperties;
import gh.paylink.transfer.service.TransferService.CallbackOutcome;
import gh.paylink.transfer.service.TransferService.ReconcileOutcome;
import java.math.BigDecimal;
import java.net.URI;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The decisions TransferService makes when a neighbour fails or disagrees (#78): the paths the
 * integration tests can't stage cheaply, such as account-service down in the middle of a reversal.
 * Every neighbour is a mock; the repository is an in-memory map, and the transaction template runs
 * its callback as it is. What each test checks is where the money and the transfer end up.
 */
class TransferServiceTest {

    private static final UUID WALLET = UUID.randomUUID();
    private static final UUID MOMO_CLEARING = UUID.randomUUID();
    private static final UUID GHIPSS_CLEARING = UUID.randomUUID();
    private static final BigDecimal AMOUNT = new BigDecimal("50.00");
    private static final Instant NOW = Instant.parse("2026-12-14T12:00:00Z");

    private final Map<UUID, Transfer> stored = new HashMap<>();
    private final TransferRepository transfers = mock(TransferRepository.class);
    private final AccountClient accounts = mock(AccountClient.class);
    private final IdempotencyKeys keys = mock(IdempotencyKeys.class);
    private final MomoClient momo = mock(MomoClient.class);
    private final GhipssClient ghipss = mock(GhipssClient.class);
    private TransferService service;

    @BeforeEach
    void setUp() {
        when(transfers.findById(any())).thenAnswer(call -> Optional.ofNullable(stored.get(call.<UUID>getArgument(0))));
        when(transfers.save(any())).thenAnswer(call -> store(call.getArgument(0)));
        when(transfers.saveAndFlush(any())).thenAnswer(call -> store(call.getArgument(0)));
        MomoProperties momoProperties = new MomoProperties(URI.create("http://momo"), Duration.ofSeconds(1),
                Duration.ofSeconds(1), "secret", Duration.ofMinutes(5), MOMO_CLEARING);
        GhipssProperties ghipssProperties = new GhipssProperties(URI.create("http://ghipss"), Duration.ofSeconds(1),
                Duration.ofSeconds(1), Duration.ofSeconds(15), GHIPSS_CLEARING, 50, 1000);
        service = new TransferService(transfers, accounts, keys,
                new TransactionTemplate(transactionManager()), momo, momoProperties, ghipss,
                ghipssProperties);
    }

    // Sending

    @Test
    void aRefusedDebitFailsTheTransferAndNothingGoesToTheRail() {
        doThrow(new PostingRejectedException(ErrorCode.INSUFFICIENT_FUNDS, "no money")).when(accounts).post(any());

        Transfer momoPayout = service.toMomo(null, WALLET, "+233241234567", AMOUNT, "rent").transfer();
        Transfer bankPayment = service.toBank(null, WALLET, "300303", "0123456789", AMOUNT, "rent").transfer();

        assertThat(momoPayout.getStatus()).isEqualTo(TransferStatus.FAILED);
        assertThat(momoPayout.getFailureReason()).isEqualTo(ErrorCode.INSUFFICIENT_FUNDS);
        assertThat(bankPayment.getStatus()).isEqualTo(TransferStatus.FAILED);
        verifyNoInteractions(momo, ghipss);
    }

    @Test
    void aPayoutMomoRefusesIsReversedToTheWallet() {
        when(momo.disburse(any(), anyString(), any(), any())).thenThrow(new RailRejectedException("PAYEE_NOT_FOUND", null));

        Transfer transfer = service.toMomo(null, WALLET, "+233241234567", AMOUNT, "rent").transfer();

        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.REVERSED);
        assertThat(transfer.getRailReason()).isEqualTo("PAYEE_NOT_FOUND");
        verify(accounts).post(PostingRequest.reversal(transfer.getId(), MOMO_CLEARING, WALLET, AMOUNT));
    }

    @Test
    void aRefusedPayoutStaysDebitedWhenItsReversalCannotBePostedYet() {
        when(momo.disburse(any(), anyString(), any(), any())).thenThrow(new RailRejectedException("PAYEE_NOT_FOUND", null));
        when(ghipss.send(any(), anyString(), anyString(), any(), any()))
                .thenThrow(new RailRejectedException("ACCOUNT_CLOSED", null));
        // The debit posts; the reversal finds account-service down. Nothing is lost: still DEBITED, in clearing.
        doThrow(new AccountServiceUnavailableException("down", null))
                .when(accounts).post(reversalFor(MOMO_CLEARING));
        doThrow(new PostingNotSentException("no token", null))
                .when(accounts).post(reversalFor(GHIPSS_CLEARING));

        Transfer momoPayout = service.toMomo(null, WALLET, "+233241234567", AMOUNT, "rent").transfer();
        Transfer bankPayment = service.toBank(null, WALLET, "300303", "0123456789", AMOUNT, "rent").transfer();

        assertThat(momoPayout.getStatus()).isEqualTo(TransferStatus.DEBITED);
        assertThat(bankPayment.getStatus()).isEqualTo(TransferStatus.DEBITED);
    }

    @Test
    void aReversalAccountServiceRefusesIsAnErrorNotASilentLoss() {
        when(momo.disburse(any(), anyString(), any(), any())).thenThrow(new RailRejectedException("PAYEE_NOT_FOUND", null));
        doThrow(new PostingRejectedException(ErrorCode.ACCOUNT_NOT_ACTIVE, "closed"))
                .when(accounts).post(reversalFor(MOMO_CLEARING));

        assertThatThrownBy(() -> service.toMomo(null, WALLET, "+233241234567", AMOUNT, "rent"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("refused the reversal").hasMessageContaining("ACCOUNT_NOT_ACTIVE");
    }

    @Test
    void dispatchLeavesATransferThatIsNoLongerDebitedAlone() {
        Transfer sent = momoSent();

        assertThat(service.dispatch(sent.getId())).isEqualTo(TransferStatus.SENT);
        verifyNoInteractions(momo, ghipss);
    }

    // The GhIPSS status job

    @Test
    void aBankTransferGhipssDoesNotKnowIsLeftForReconciliationToFlag() {
        Transfer sent = bankSent();
        when(ghipss.status(sent.getId())).thenReturn(Optional.empty());

        service.checkBankTransfer(sent.getId());

        assertThat(stored.get(sent.getId()).getStatus()).isEqualTo(TransferStatus.SENT);
        verifyNoInteractions(accounts);
    }

    @Test
    void theStatusJobAsksTheRailOnlyAboutSentBankTransfers() {
        service.checkBankTransfer(momoSent().getId());
        service.checkBankTransfer(bankDebited().getId());

        verifyNoInteractions(ghipss);
    }

    @Test
    void aRejectionWithoutAReasonIsRecordedAsGhipssRejected() {
        Transfer sent = bankSent();
        when(ghipss.status(sent.getId()))
                .thenReturn(Optional.of(new GhipssClient.BankTransfer(UUID.randomUUID(), sent.getId().toString(), "REJECTED", null)));

        service.checkBankTransfer(sent.getId());

        assertThat(stored.get(sent.getId()).getStatus()).isEqualTo(TransferStatus.REVERSED);
        assertThat(stored.get(sent.getId()).getRailReason()).isEqualTo("GHIPSS_REJECTED");
    }

    // Reconciliation

    @Test
    void reconcilingSkipsTransfersThatAreNotStuckWhereItLooks() {
        Transfer sent = momoSent();
        Transfer wallet = store(Transfer.walletToWallet(WALLET, UUID.randomUUID(), AMOUNT, "lunch"));
        wallet.moveTo(TransferStatus.DEBITED);
        wallet.moveTo(TransferStatus.SENT);

        assertThat(service.reconcilePending(sent.getId())).isEqualTo(ReconcileOutcome.SKIPPED);
        assertThat(service.reconcileSent(wallet.getId(), Duration.ofMinutes(30), NOW)).isEqualTo(ReconcileOutcome.SKIPPED);
        verifyNoInteractions(accounts, momo, ghipss);
    }

    @Test
    void aStuckPendingTransferWaitsWhenAccountServiceStillDoesNotAnswer() {
        Transfer pending = store(Transfer.toMomo(WALLET, "+233241234567", AMOUNT, "rent"));
        doThrow(new AccountServiceUnavailableException("down", null)).when(accounts).post(any());

        assertThat(service.reconcilePending(pending.getId())).isEqualTo(ReconcileOutcome.WAITING);
        assertThat(stored.get(pending.getId()).getStatus()).isEqualTo(TransferStatus.PENDING);
        verifyNoInteractions(momo);
    }

    @Test
    void aStuckPendingBankTransferIsDebitedIntoGhipssClearingThenSent() {
        Transfer pending = store(Transfer.toBank(WALLET, "300303", "0123456789", AMOUNT, "rent"));
        when(ghipss.send(any(), anyString(), anyString(), any(), any()))
                .thenReturn(new GhipssClient.BankTransfer(UUID.randomUUID(), pending.getId().toString(), "PROCESSING", null));

        assertThat(service.reconcilePending(pending.getId())).isEqualTo(ReconcileOutcome.SENT);
        verify(accounts).post(PostingRequest.transfer(pending.getId(), WALLET, GHIPSS_CLEARING, AMOUNT));
    }

    @Test
    void aStuckSentTransferWaitsWhenItsRailGivesNoClearAnswer() {
        Transfer sent = momoSent();
        when(momo.status(sent.getId())).thenThrow(new RailUnavailableException("timeout", null));

        assertThat(service.reconcileSent(sent.getId(), Duration.ofMinutes(30), NOW)).isEqualTo(ReconcileOutcome.WAITING);
        assertThat(stored.get(sent.getId()).getStatus()).isEqualTo(TransferStatus.SENT);
    }

    @Test
    void aPayoutTheRailFailedWaitsWhenItsReversalCannotBePostedYet() {
        Transfer sent = momoSent();
        when(momo.status(sent.getId()))
                .thenReturn(Optional.of(new MomoClient.Disbursement(UUID.fromString(sent.getRailReference()),
                        sent.getId().toString(), "FAILED", null)));
        doThrow(new AccountServiceUnavailableException("down", null)).when(accounts).post(any());

        assertThat(service.reconcileSent(sent.getId(), Duration.ofMinutes(30), NOW)).isEqualTo(ReconcileOutcome.WAITING);
        assertThat(stored.get(sent.getId()).getStatus()).isEqualTo(TransferStatus.SENT);
    }

    @Test
    void aBankTransferTheRailRejectedIsReversedOnReconciliation() {
        Transfer sent = bankSent();
        when(ghipss.status(sent.getId()))
                .thenReturn(Optional.of(new GhipssClient.BankTransfer(null, sent.getId().toString(), "REJECTED", "ACCOUNT_CLOSED")));

        assertThat(service.reconcileSent(sent.getId(), Duration.ofMinutes(30), NOW)).isEqualTo(ReconcileOutcome.REVERSED);
        assertThat(stored.get(sent.getId()).getRailReason()).isEqualTo("ACCOUNT_CLOSED");
        verify(accounts).post(PostingRequest.reversal(sent.getId(), GHIPSS_CLEARING, WALLET, AMOUNT));
    }

    // MoMo callbacks

    @Test
    void aCallbackForAnotherAmountIsAConflictAndChangesNothing() {
        Transfer sent = momoSent();

        assertThat(service.momoCallback(callback(sent, "SUCCESSFUL", "49.99"))).isEqualTo(CallbackOutcome.CONFLICT);
        assertThat(service.momoCallback(callback(sent, "SUCCESSFUL", null))).isEqualTo(CallbackOutcome.CONFLICT);
        assertThat(stored.get(sent.getId()).getStatus()).isEqualTo(TransferStatus.SENT);
    }

    @Test
    void aCallbackBeforeTheDebitWasConfirmedIsAConflict() {
        Transfer pending = store(Transfer.toMomo(WALLET, "+233241234567", AMOUNT, "rent"));

        assertThat(service.momoCallback(callback(pending, "SUCCESSFUL", "50.00"))).isEqualTo(CallbackOutcome.CONFLICT);
        assertThat(stored.get(pending.getId()).getStatus()).isEqualTo(TransferStatus.PENDING);
    }

    @Test
    void aFailedCallbackAsksToBeSentAgainWhenItsReversalCannotBePosted() {
        Transfer sent = momoSent();
        doThrow(new PostingNotSentException("no token", null)).when(accounts).post(any());

        assertThat(service.momoCallback(callback(sent, "FAILED", "50.00"))).isEqualTo(CallbackOutcome.RETRY_LATER);
        assertThat(stored.get(sent.getId()).getStatus()).isEqualTo(TransferStatus.SENT);
    }

    @Test
    void aFailedCallbackWithoutAReasonIsRecordedAsMomoFailed() {
        Transfer sent = momoSent();

        assertThat(service.momoCallback(callback(sent, "FAILED", "50.00"))).isEqualTo(CallbackOutcome.APPLIED);
        assertThat(stored.get(sent.getId()).getStatus()).isEqualTo(TransferStatus.REVERSED);
        assertThat(stored.get(sent.getId()).getRailReason()).isEqualTo("MOMO_FAILED");
    }

    @Test
    void aCallbackThatIsNeitherPaidNorFailedIsIgnored() {
        Transfer sent = momoSent();

        assertThat(service.momoCallback(callback(sent, "PENDING", "50.00"))).isEqualTo(CallbackOutcome.IGNORED);
        assertThat(stored.get(sent.getId()).getStatus()).isEqualTo(TransferStatus.SENT);
    }

    @Test
    void aCallbackWithAReferenceThatIsNotATransferIdIsUnknown() {
        MomoCallback garbage = new MomoCallback("not-a-uuid", "DISBURSEMENT", "SUCCESSFUL", null, UUID.randomUUID(),
                "50.00", "GHS");

        assertThat(service.momoCallback(garbage)).isEqualTo(CallbackOutcome.UNKNOWN);
        assertThat(service.momoCallback(new MomoCallback(null, "DISBURSEMENT", "SUCCESSFUL", null, UUID.randomUUID(),
                "50.00", "GHS"))).isEqualTo(CallbackOutcome.UNKNOWN);
    }

    // Idempotency keys and concurrent writers

    @Test
    void aKeyAnotherRequestClaimedFirstReturnsThatRequestsTransfer() {
        Transfer earlier = momoSent();
        IdempotentRequest key = new IdempotentRequest("customer-1", UUID.randomUUID(), "hash");
        when(keys.claim(eq(key), any())).thenReturn(false);
        when(keys.transferFor(key)).thenReturn(Optional.of(earlier.getId()));

        TransferService.Result result = service.toMomo(key, WALLET, "+233241234567", AMOUNT, "rent");

        assertThat(result.replayed()).isTrue();
        assertThat(result.transfer().getId()).isEqualTo(earlier.getId());
        verifyNoInteractions(accounts, momo);
    }

    @Test
    void aKeyHeldByAnotherRequestPastTheLockTimeoutIsInProgress() {
        IdempotentRequest key = new IdempotentRequest("customer-1", UUID.randomUUID(), "hash");
        when(keys.claim(eq(key), any())).thenThrow(new DataAccessResourceFailureException("lock",
                new SQLException("canceling statement due to lock timeout", "55P03")));

        assertThatThrownBy(() -> service.toMomo(key, WALLET, "+233241234567", AMOUNT, "rent"))
                .isInstanceOf(KeyInProgressException.class);
    }

    @Test
    void anyOtherDatabaseErrorWhileClaimingAKeyIsNotMistakenForAKeyInProgress() {
        IdempotentRequest key = new IdempotentRequest("customer-1", UUID.randomUUID(), "hash");
        DataAccessResourceFailureException down = new DataAccessResourceFailureException("connection refused",
                new SQLException("connection refused", "08001"));
        when(keys.claim(eq(key), any())).thenThrow(down);

        assertThatThrownBy(() -> service.toMomo(key, WALLET, "+233241234567", AMOUNT, "rent")).isSameAs(down);
        verifyNoInteractions(accounts);
    }

    @Test
    void anUpdateLosingToAnotherWriterIsRetriedAndGivesUpAfterThreeTries() {
        Transfer sent = momoSent();
        AtomicInteger conflicts = new AtomicInteger(2);
        doAnswer(call -> {
            if (conflicts.getAndDecrement() > 0) {
                throw new OptimisticLockingFailureException("another writer");
            }
            return store(call.getArgument(0));
        }).when(transfers).saveAndFlush(any());

        assertThat(service.momoCallback(callback(sent, "SUCCESSFUL", "50.00"))).isEqualTo(CallbackOutcome.APPLIED);
        assertThat(stored.get(sent.getId()).getStatus()).isEqualTo(TransferStatus.COMPLETED);

        Transfer another = momoSent();
        doThrow(new OptimisticLockingFailureException("another writer")).when(transfers).saveAndFlush(any());
        assertThatThrownBy(() -> service.momoCallback(callback(another, "SUCCESSFUL", "50.00")))
                .isInstanceOf(OptimisticLockingFailureException.class);
        verify(accounts, never()).post(reversalFor(MOMO_CLEARING));
    }

    // Helpers

    private Transfer store(Transfer transfer) {
        stored.put(transfer.getId(), transfer);
        return transfer;
    }

    private Transfer momoSent() {
        Transfer transfer = store(Transfer.toMomo(WALLET, "+233241234567", AMOUNT, "rent"));
        transfer.moveTo(TransferStatus.DEBITED);
        transfer.sentToRail(UUID.randomUUID().toString());
        return transfer;
    }

    private Transfer bankDebited() {
        Transfer transfer = store(Transfer.toBank(WALLET, "300303", "0123456789", AMOUNT, "rent"));
        transfer.moveTo(TransferStatus.DEBITED);
        return transfer;
    }

    private Transfer bankSent() {
        Transfer transfer = bankDebited();
        transfer.sentToRail(UUID.randomUUID().toString());
        return transfer;
    }

    private static MomoCallback callback(Transfer transfer, String status, String amount) {
        return new MomoCallback(transfer.getId().toString(), "DISBURSEMENT", status, null,
                UUID.fromString(transfer.getRailReference() == null ? UUID.randomUUID().toString() : transfer.getRailReference()),
                amount, "GHS");
    }

    /** Runs each callback with a status it can mark rollback-only, and commits nothing. */
    private static PlatformTransactionManager transactionManager() {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        return manager;
    }

    private static PostingRequest reversalFor(UUID clearing) {
        return org.mockito.ArgumentMatchers.argThat(request -> request != null && "REVERSAL".equals(request.postingType())
                && clearing.equals(request.debitAccountId()));
    }
}
