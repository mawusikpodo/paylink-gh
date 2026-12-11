package gh.paylink.account.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gh.paylink.account.IntegrationTest;
import gh.paylink.account.domain.Direction;
import gh.paylink.account.domain.LedgerEntry;
import gh.paylink.account.domain.LedgerEntryRepository;
import gh.paylink.account.domain.PostingType;
import gh.paylink.account.reconciliation.ReconciliationJob;
import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class PostingServiceIT extends IntegrationTest {

    @Autowired
    private LedgerEntryRepository entries;

    @Autowired
    private ReconciliationJob reconciliation;

    private final ExecutorService pool = Executors.newFixedThreadPool(32);

    @AfterEach
    void shutDown() throws InterruptedException {
        pool.shutdownNow();
        pool.awaitTermination(10, TimeUnit.SECONDS);
    }

    @Test
    void transferWritesOneDebitAndOneCreditAndMovesTheBalances() {
        UUID ama = newWallet("200.00");
        UUID kofi = newWallet();
        UUID transferId = UUID.randomUUID();

        PostingResult result = transfer(transferId, ama, kofi, "75.25");

        assertThat(result.replayed()).isFalse();
        assertThat(balance(ama)).isEqualByComparingTo("124.75");
        assertThat(balance(kofi)).isEqualByComparingTo("75.25");
        List<LedgerEntry> posting = entries.findByTransferIdAndPostingType(transferId, PostingType.TRANSFER);
        assertThat(posting).extracting(LedgerEntry::getDirection)
                .containsExactlyInAnyOrder(Direction.DEBIT, Direction.CREDIT);
        assertThat(posting).allSatisfy(e -> assertThat(e.getAmount()).isEqualByComparingTo("75.25"));
    }

    @Test
    void insufficientFundsChangesNothing() {
        UUID ama = newWallet("50.00");
        UUID kofi = newWallet();
        UUID transferId = UUID.randomUUID();

        assertThatThrownBy(() -> transfer(transferId, ama, kofi, "50.01"))
                .isInstanceOfSatisfying(PayLinkException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.INSUFFICIENT_FUNDS));

        assertThat(balance(ama)).isEqualByComparingTo("50.00");
        assertThat(balance(kofi)).isEqualByComparingTo("0.00");
        assertThat(entries.findByTransferIdAndPostingType(transferId, PostingType.TRANSFER)).isEmpty();
    }

    @Test
    void unknownAccountIsRejected() {
        UUID ama = newWallet("10.00");
        assertThatThrownBy(() -> transfer(UUID.randomUUID(), ama, UUID.randomUUID(), "1.00"))
                .isInstanceOfSatisfying(PayLinkException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.ACCOUNT_NOT_FOUND));
    }

    @Test
    void replayingAPostingReturnsTheOriginalAndDebitsOnce() {
        UUID ama = newWallet("100.00");
        UUID kofi = newWallet();
        UUID transferId = UUID.randomUUID();

        transfer(transferId, ama, kofi, "30.00");
        PostingResult replay = transfer(transferId, ama, kofi, "30.00");

        assertThat(replay.replayed()).isTrue();
        assertThat(balance(ama)).isEqualByComparingTo("70.00");
        assertThat(balance(kofi)).isEqualByComparingTo("30.00");
    }

    @Test
    void reusingATransferIdWithDifferentDetailsIsRejected() {
        UUID ama = newWallet("100.00");
        UUID kofi = newWallet();
        UUID transferId = UUID.randomUUID();
        transfer(transferId, ama, kofi, "30.00");

        assertThatThrownBy(() -> transfer(transferId, ama, kofi, "31.00"))
                .isInstanceOfSatisfying(PayLinkException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.IDEMPOTENCY_KEY_REUSED));
        assertThat(balance(ama)).isEqualByComparingTo("70.00");
    }

    @Test
    void reversalUndoesATransferUnderTheSameTransferId() {
        UUID ama = newWallet("100.00");
        UUID kofi = newWallet();
        UUID transferId = UUID.randomUUID();
        transfer(transferId, ama, kofi, "40.00");

        postingService.post(new PostingCommand(transferId, PostingType.REVERSAL, kofi, ama, new BigDecimal("40.00")));

        assertThat(balance(ama)).isEqualByComparingTo("100.00");
        assertThat(balance(kofi)).isEqualByComparingTo("0.00");
    }

    /** The Phase 1 gate: 100 parallel transfers keep the total constant and no wallet goes negative. */
    @Test
    void hundredParallelTransfersKeepTheTotalConstant() throws Exception {
        List<UUID> wallets = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            wallets.add(newWallet("100.00"));
        }
        BigDecimal totalBefore = total(wallets);
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger refused = new AtomicInteger();

        List<Callable<Void>> transfers = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            transfers.add(() -> {
                ThreadLocalRandom random = ThreadLocalRandom.current();
                UUID from = wallets.get(random.nextInt(wallets.size()));
                UUID to = wallets.get(random.nextInt(wallets.size()));
                while (to.equals(from)) {
                    to = wallets.get(random.nextInt(wallets.size()));
                }
                // Up to 60.00, so some transfers hit an empty wallet and must be refused.
                String amount = BigDecimal.valueOf(random.nextInt(1, 6001), 2).toPlainString();
                try {
                    transfer(UUID.randomUUID(), from, to, amount);
                    succeeded.incrementAndGet();
                } catch (PayLinkException e) {
                    assertThat(e.code()).isEqualTo(ErrorCode.INSUFFICIENT_FUNDS);
                    refused.incrementAndGet();
                }
                return null;
            });
        }
        runAll(transfers);

        assertThat(succeeded.get() + refused.get()).isEqualTo(100);
        assertThat(succeeded.get()).isPositive();
        assertThat(total(wallets)).isEqualByComparingTo(totalBefore);
        assertThat(wallets).allSatisfy(w -> assertThat(balance(w)).isNotNegative());
        assertThat(reconciliation.reconcile()).isEmpty();
    }

    @Test
    void concurrentDebitsOfOneWalletNeverOverspend() throws Exception {
        UUID hot = newWallet("100.00");
        UUID sink = newWallet();
        AtomicInteger succeeded = new AtomicInteger();

        List<Callable<Void>> debits = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            debits.add(() -> {
                try {
                    transfer(UUID.randomUUID(), hot, sink, "10.00");
                    succeeded.incrementAndGet();
                } catch (PayLinkException e) {
                    assertThat(e.code()).isEqualTo(ErrorCode.INSUFFICIENT_FUNDS);
                }
                return null;
            });
        }
        runAll(debits);

        assertThat(succeeded.get()).isEqualTo(10);
        assertThat(balance(hot)).isEqualByComparingTo("0.00");
        assertThat(balance(sink)).isEqualByComparingTo("100.00");
    }

    @Test
    void oppositeTransfersDoNotDeadlock() throws Exception {
        UUID ama = newWallet("1000.00");
        UUID kofi = newWallet("1000.00");

        List<Callable<Void>> transfers = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            transfers.add(() -> {
                transfer(UUID.randomUUID(), ama, kofi, "1.00");
                return null;
            });
            transfers.add(() -> {
                transfer(UUID.randomUUID(), kofi, ama, "1.00");
                return null;
            });
        }
        runAll(transfers);

        assertThat(balance(ama)).isEqualByComparingTo("1000.00");
        assertThat(balance(kofi)).isEqualByComparingTo("1000.00");
    }

    @Test
    void identicalConcurrentPostingsDebitOnce() throws Exception {
        UUID ama = newWallet("100.00");
        UUID kofi = newWallet();
        UUID transferId = UUID.randomUUID();
        AtomicInteger created = new AtomicInteger();

        List<Callable<Void>> retries = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            retries.add(() -> {
                if (!transfer(transferId, ama, kofi, "25.00").replayed()) {
                    created.incrementAndGet();
                }
                return null;
            });
        }
        runAll(retries);

        assertThat(created.get()).isEqualTo(1);
        assertThat(balance(ama)).isEqualByComparingTo("75.00");
        assertThat(balance(kofi)).isEqualByComparingTo("25.00");
    }

    private PostingResult transfer(UUID transferId, UUID from, UUID to, String amount) {
        return postingService.post(new PostingCommand(transferId, PostingType.TRANSFER, from, to, new BigDecimal(amount)));
    }

    private BigDecimal total(List<UUID> wallets) {
        return wallets.stream().map(this::balance).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Runs every task at once and rethrows the first failure, so a deadlock or assertion fails the test. */
    private void runAll(List<Callable<Void>> tasks) throws Exception {
        List<Future<Void>> futures = pool.invokeAll(tasks, 60, TimeUnit.SECONDS);
        for (Future<Void> future : futures) {
            future.get();
        }
    }
}
