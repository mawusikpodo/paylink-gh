package gh.paylink.transfer.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gh.paylink.transfer.Containers;
import gh.paylink.transfer.IntegrationTest;
import gh.paylink.transfer.domain.Transfer;
import gh.paylink.transfer.domain.TransferRepository;
import gh.paylink.transfer.domain.TransferStatus;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class TransferServiceIT extends IntegrationTest {

    @Autowired
    private TransferService transfers;

    @Autowired
    private TransferRepository repository;

    /** The Phase 1 gate, end to end: 100 parallel transfers through both services. */
    @Test
    void hundredParallelTransfersKeepTheTotalConstant() throws Exception {
        List<UUID> wallets = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            wallets.add(accounts.newWallet("100.00"));
        }
        BigDecimal totalBefore = total(wallets);

        List<Callable<Transfer>> tasks = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            tasks.add(() -> {
                ThreadLocalRandom random = ThreadLocalRandom.current();
                UUID from = wallets.get(random.nextInt(wallets.size()));
                UUID to = wallets.get(random.nextInt(wallets.size()));
                while (to.equals(from)) {
                    to = wallets.get(random.nextInt(wallets.size()));
                }
                return transfers.walletToWallet(from, to, BigDecimal.valueOf(random.nextInt(1, 6001), 2), null);
            });
        }
        List<Transfer> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(16)) {
            for (Future<Transfer> f : pool.invokeAll(tasks, 2, TimeUnit.MINUTES)) {
                results.add(f.get());
            }
        }

        Map<TransferStatus, Long> byStatus = results.stream()
                .collect(Collectors.groupingBy(Transfer::getStatus, Collectors.counting()));
        assertThat(byStatus.keySet()).isSubsetOf(TransferStatus.COMPLETED, TransferStatus.FAILED);
        assertThat(byStatus.get(TransferStatus.COMPLETED)).isPositive();
        assertThat(total(wallets)).isEqualByComparingTo(totalBefore);
        assertThat(wallets).allSatisfy(w -> assertThat(accounts.balance(w)).isNotNegative());

        // What each wallet gained and lost in COMPLETED transfers must explain its balance exactly.
        Map<UUID, BigDecimal> expected = wallets.stream()
                .collect(Collectors.toMap(Function.identity(), w -> new BigDecimal("100.00")));
        results.stream().filter(t -> t.getStatus() == TransferStatus.COMPLETED).forEach(t -> {
            expected.merge(t.getSourceAccountId(), t.getAmount().negate(), BigDecimal::add);
            expected.merge(UUID.fromString(t.getDestination()), t.getAmount(), BigDecimal::add);
        });
        expected.forEach((wallet, amount) -> assertThat(accounts.balance(wallet)).isEqualByComparingTo(amount));
    }

    /**
     * account-service hangs past the read timeout. The transfer must stay PENDING, not FAILED,
     * because the debit may still land, and here it does. This is why Phase 3 adds a job that
     * settles PENDING transfers by retrying the idempotent posting.
     */
    @Test
    void timeoutLeavesTheTransferPendingBecauseTheDebitMayStillLand() throws Exception {
        UUID ama = accounts.newWallet("50.00");
        UUID kofi = accounts.newWallet();
        var docker = Containers.ACCOUNT_SERVICE.getDockerClient();
        String container = Containers.ACCOUNT_SERVICE.getContainerId();

        UUID transferId;
        docker.pauseContainerCmd(container).exec();
        try {
            Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(
                    () -> transfers.walletToWallet(ama, kofi, new BigDecimal("30.00"), null));
            assertThat(thrown).isInstanceOf(TransferOutcomeUnknownException.class);
            transferId = ((TransferOutcomeUnknownException) thrown).transferId();
        } finally {
            docker.unpauseContainerCmd(container).exec();
        }

        assertThat(repository.findById(transferId)).get()
                .extracting(Transfer::getStatus).isEqualTo(TransferStatus.PENDING);
        // The request was already sent; once account-service wakes up it applies the posting.
        Instant deadline = Instant.now().plus(Duration.ofSeconds(15));
        while (accounts.balance(kofi).signum() == 0 && Instant.now().isBefore(deadline)) {
            Thread.sleep(200);
        }
        assertThat(accounts.balance(kofi)).isEqualByComparingTo("30.00");
        assertThat(accounts.balance(ama)).isEqualByComparingTo("20.00");
    }

    @Test
    void sameSourceAndDestinationNeverReachesAccountService() {
        UUID ama = UUID.randomUUID();
        assertThatThrownBy(() -> transfers.walletToWallet(ama, ama, BigDecimal.ONE, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private BigDecimal total(List<UUID> wallets) {
        return wallets.stream().map(accounts::balance).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
