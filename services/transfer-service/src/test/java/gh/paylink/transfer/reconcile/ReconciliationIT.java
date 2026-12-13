package gh.paylink.transfer.reconcile;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.transfer.Containers;
import gh.paylink.transfer.GhipssRail;
import gh.paylink.transfer.IntegrationTest;
import gh.paylink.transfer.MomoRail;
import gh.paylink.transfer.OutboxRows;
import gh.paylink.transfer.client.AccountClient;
import gh.paylink.transfer.client.PostingRequest;
import gh.paylink.transfer.domain.Transfer;
import gh.paylink.transfer.domain.TransferRepository;
import gh.paylink.transfer.domain.TransferStatus;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * #58: stuck transfers are found and settled against the real account-service and both rail
 * simulators, or flagged for an admin. Transfers are made stuck the way it happens: a lost MoMo
 * callback, a debit whose answer was lost, a rail that forgot a payout. The job runs when a test calls
 * it; the status and dispatch jobs are slowed down so that only reconciliation acts.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "paylink.rails.ghipss.poll-interval=1h",
        "paylink.resilience.dispatch-interval=1h"})
class ReconciliationIT extends IntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String BANK = "300302";
    private static final String BANK_ACCOUNT = "2020000000014";

    @DynamicPropertySource
    static void rails(DynamicPropertyRegistry registry) {
        registry.add("paylink.rails.momo.url", MomoRail::url);
        registry.add("paylink.rails.ghipss.url", GhipssRail::url);
    }

    @Autowired
    private ReconciliationJob job;

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private TransferRepository transfers;

    @Autowired
    private AccountClient ledger;

    @Autowired
    private MeterRegistry meters;

    private final UUID amaLogin = UUID.randomUUID();

    @AfterEach
    void noFaults() {
        MomoRail.noFaults();
        GhipssRail.noFaults();
    }

    @Test
    void aMomoPayoutWhoseCallbackWasLostIsCompletedFromTheRailsStatus() {
        MomoRail.faults("{\"lostCallbackRate\": 1}");
        UUID wallet = accounts.newWallet(amaLogin, "100.00");
        String id = momo(wallet, "30.00");
        assertThat(status(id)).isEqualTo("SENT");
        double before = count("sent", "completed");

        sentMinutesAgo(id, 6);
        reconcileUntil(id, "COMPLETED");

        assertThat(accounts.balance(wallet)).isEqualByComparingTo("70.00");
        assertThat(OutboxRows.statuses(jdbc, id)).containsExactly("PENDING", "DEBITED", "SENT", "COMPLETED");
        assertThat(count("sent", "completed")).isEqualTo(before + 1);
    }

    @Test
    void aMomoPayoutThatFailedWithoutACallbackIsReversedAndTheWalletCreditedBack() {
        MomoRail.faults("{\"lostCallbackRate\": 1, \"rejectionRate\": 1}");
        UUID wallet = accounts.newWallet(amaLogin, "100.00");
        String id = momo(wallet, "40.00");
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("60.00");
        double before = count("sent", "reversed");

        sentMinutesAgo(id, 6);
        reconcileUntil(id, "REVERSED");

        assertThat(accounts.balance(wallet)).isEqualByComparingTo("100.00");
        assertThat(railReason(id)).isEqualTo("PAYEE_NOT_FOUND");
        assertThat(count("sent", "reversed")).isEqualTo(before + 1);
    }

    @Test
    void aPayoutTheRailNoLongerKnowsIsFlaggedNotReversedAndLeftAlone() throws SQLException {
        MomoRail.faults("{\"lostCallbackRate\": 1}");
        UUID wallet = accounts.newWallet(amaLogin, "100.00");
        String id = momo(wallet, "25.00");
        forget("momo_db", "DELETE FROM momo_transaction WHERE reference = ?", id);
        double before = count("sent", "flagged");

        sentMinutesAgo(id, 6);
        assertThat(job.reconcile()).isTrue();

        assertThat(status(id)).isEqualTo("SENT");
        assertThat(flagReason(id)).isEqualTo("UNKNOWN_TO_RAIL");
        assertThat(accounts.balance(wallet)).as("no money moves on a flag").isEqualByComparingTo("75.00");
        assertThat(count("sent", "flagged")).isEqualTo(before + 1);

        job.reconcile();
        assertThat(count("sent", "flagged")).as("a flagged transfer is not looked at again").isEqualTo(before + 1);
        assertThat(meters.get("paylink.transfers.flagged").gauge().value()).isGreaterThanOrEqualTo(1);
    }

    @Test
    void aBankTransferGhipssNoLongerKnowsIsFlagged() throws SQLException {
        UUID wallet = accounts.newWallet(amaLogin, "500.00");
        String id = bank(wallet, "150.00");
        assertThat(status(id)).isEqualTo("SENT");
        forget("ghipss_db", "DELETE FROM bank_transfer WHERE reference = ?", id);

        sentMinutesAgo(id, 6);
        job.reconcile();

        assertThat(status(id)).isEqualTo("SENT");
        assertThat(flagReason(id)).isEqualTo("UNKNOWN_TO_RAIL");
    }

    @Test
    void aSettledBankTransferTheStatusJobMissedIsCompleted() {
        UUID wallet = accounts.newWallet(amaLogin, "500.00");
        String id = bank(wallet, "120.00");

        sentMinutesAgo(id, 6);
        reconcileUntil(id, "COMPLETED");

        assertThat(accounts.balance(wallet)).isEqualByComparingTo("380.00");
    }

    @Test
    void aPendingTransferWhoseDebitLandedIsCompletedWithoutASecondDebit() {
        UUID ama = accounts.newWallet(amaLogin, "100.00");
        UUID kofi = accounts.newWallet();
        Transfer transfer = transfers.save(Transfer.walletToWallet(ama, kofi, new BigDecimal("30.00"), null));
        // The debit reached the ledger; its answer did not reach transfer-service.
        ledger.post(PostingRequest.transfer(transfer.getId(), ama, kofi, transfer.getAmount()));
        double before = count("pending", "completed");

        pendingMinutesAgo(transfer.getId(), 2);
        job.reconcile();

        assertThat(status(transfer.getId().toString())).isEqualTo("COMPLETED");
        assertThat(accounts.balance(ama)).isEqualByComparingTo("70.00");
        assertThat(accounts.balance(kofi)).isEqualByComparingTo("30.00");
        assertThat(count("pending", "completed")).isEqualTo(before + 1);
    }

    @Test
    void aPendingTransferWhoseDebitNeverArrivedIsDebitedNow() {
        UUID ama = accounts.newWallet(amaLogin, "100.00");
        UUID kofi = accounts.newWallet();
        Transfer transfer = transfers.save(Transfer.walletToWallet(ama, kofi, new BigDecimal("45.00"), null));

        pendingMinutesAgo(transfer.getId(), 2);
        job.reconcile();

        assertThat(status(transfer.getId().toString())).isEqualTo("COMPLETED");
        assertThat(accounts.balance(ama)).isEqualByComparingTo("55.00");
        assertThat(accounts.balance(kofi)).isEqualByComparingTo("45.00");
    }

    @Test
    void aPendingTransferTheLedgerRefusesFails() {
        UUID ama = accounts.newWallet(amaLogin, "10.00");
        Transfer transfer = transfers.save(Transfer.walletToWallet(ama, accounts.newWallet(), new BigDecimal("50.00"),
                null));
        double before = count("pending", "failed");

        pendingMinutesAgo(transfer.getId(), 2);
        job.reconcile();

        assertThat(status(transfer.getId().toString())).isEqualTo("FAILED");
        assertThat(jdbc.sql("SELECT failure_reason FROM transfer WHERE id = :id").param("id", transfer.getId())
                .query(String.class).single()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(accounts.balance(ama)).isEqualByComparingTo("10.00");
        assertThat(count("pending", "failed")).isEqualTo(before + 1);
    }

    @Test
    void recentTransfersAreLeftToFinishOnTheirOwn() {
        UUID ama = accounts.newWallet(amaLogin, "100.00");
        Transfer transfer = transfers.save(Transfer.walletToWallet(ama, accounts.newWallet(), new BigDecimal("5.00"),
                null));

        job.reconcile();

        assertThat(status(transfer.getId().toString())).isEqualTo("PENDING");
        assertThat(accounts.balance(ama)).isEqualByComparingTo("100.00");
    }

    @Test
    void oneInstanceRunsAtATime() throws SQLException {
        UUID ama = accounts.newWallet(amaLogin, "100.00");
        Transfer transfer = transfers.save(Transfer.walletToWallet(ama, accounts.newWallet(), new BigDecimal("5.00"),
                null));
        pendingMinutesAgo(transfer.getId(), 2);

        try (Connection other = postgres("transfer_db_tests")) {
            // Another instance is reconciling.
            other.createStatement().execute("SELECT pg_advisory_lock(" + ReconciliationJob.LOCK_KEY + ")");

            assertThat(job.reconcile()).isFalse();
            assertThat(status(transfer.getId().toString())).isEqualTo("PENDING");

            other.createStatement().execute("SELECT pg_advisory_unlock(" + ReconciliationJob.LOCK_KEY + ")");
        }
        assertThat(job.reconcile()).isTrue();
        assertThat(status(transfer.getId().toString())).isEqualTo("COMPLETED");
    }

    private String momo(UUID wallet, String amount) {
        return create("""
                {"type": "MOMO", "sourceAccountId": "%s", "destinationPhone": "+233241234567", "amount": %s}"""
                .formatted(wallet, amount));
    }

    private String bank(UUID wallet, String amount) {
        return create("""
                {"type": "BANK", "sourceAccountId": "%s", "destinationBankCode": "%s",
                 "destinationAccountNumber": "%s", "amount": %s}""".formatted(wallet, BANK, BANK_ACCOUNT, amount));
    }

    private String create(String body) {
        MvcTestResult result = mvc.post().uri("/transfers").header("Authorization", "Bearer " + TOKENS.customer(amaLogin))
                .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
        assertThat(result).hasStatus(202);
        return JSON.readTree(result.getResponse().getContentAsByteArray()).get("id").asString();
    }

    /** Runs the job until the transfer reaches {@code status}: the simulator settles a couple of seconds after a send. */
    private void reconcileUntil(String id, String status) {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(20));
        while (!status.equals(status(id))) {
            assertThat(Instant.now()).as("transfer %s reaches %s; it is %s", id, status, status(id)).isBefore(deadline);
            job.reconcile();
            sleep();
        }
    }

    private void sentMinutesAgo(String id, int minutes) {
        age(UUID.fromString(id), "SENT", minutes);
    }

    private void pendingMinutesAgo(UUID id, int minutes) {
        age(id, "PENDING", minutes);
    }

    private void age(UUID id, String status, int minutes) {
        int updated = jdbc.sql("UPDATE transfer SET updated_at = now() - make_interval(mins => :m) "
                        + "WHERE id = :id AND status = :status")
                .param("m", minutes).param("id", id).param("status", status).update();
        assertThat(updated).as("transfer %s is %s", id, status).isEqualTo(1);
    }

    private String status(String id) {
        return jdbc.sql("SELECT status FROM transfer WHERE id = :id").param("id", UUID.fromString(id))
                .query(String.class).single();
    }

    private String flagReason(String id) {
        return jdbc.sql("SELECT flag_reason FROM transfer WHERE id = :id AND flagged_at IS NOT NULL")
                .param("id", UUID.fromString(id)).query(String.class).optional().orElse(null);
    }

    private String railReason(String id) {
        return jdbc.sql("SELECT rail_reason FROM transfer WHERE id = :id").param("id", UUID.fromString(id))
                .query(String.class).single();
    }

    private double count(String stuckIn, String outcome) {
        var counter = meters.find("paylink.reconciliation").tag("stuck_in", stuckIn).tag("outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }

    /** The rail loses its record of the payout: a case only a person can settle. */
    private static void forget(String database, String sql, String reference) throws SQLException {
        try (Connection rail = postgres(database); var statement = rail.prepareStatement(sql)) {
            statement.setString(1, reference);
            assertThat(statement.executeUpdate()).as("the rail had the payout").isEqualTo(1);
        }
    }

    private static Connection postgres(String database) throws SQLException {
        String url = Containers.POSTGRES.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + database + "$1");
        return DriverManager.getConnection(url, Containers.POSTGRES.getUsername(), Containers.POSTGRES.getPassword());
    }

    private static void sleep() {
        try {
            Thread.sleep(500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
