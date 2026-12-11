package gh.paylink.transfer.web;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.transfer.IntegrationTest;
import gh.paylink.transfer.idempotency.IdempotencyKeyCleanup;
import gh.paylink.transfer.idempotency.IdempotentRequest;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** #52: Idempotency-Key on POST /transfers, against real auth-service and account-service. */
@AutoConfigureMockMvc
class IdempotencyIT extends IntegrationTest {

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private IdempotencyKeyCleanup cleanup;

    private final UUID amaLogin = UUID.randomUUID();
    private final String ama = TOKENS.customer(amaLogin);

    @Test
    void aRetryWithTheSameKeyGetsTheFirstTransferAndMovesMoneyOnce() {
        UUID wallet = accounts.newWallet(amaLogin, "100.00");
        UUID kofi = accounts.newWallet();
        UUID key = UUID.randomUUID();

        MvcTestResult first = transfer(key, wallet, kofi, "30.00");
        MvcTestResult retry = transfer(key, wallet, kofi, "30");

        assertThat(first).hasStatus(201).doesNotContainHeader("Idempotent-Replayed");
        assertThat(retry).hasStatus(201).hasHeader("Idempotent-Replayed", "true").bodyJson()
                .hasPathSatisfying("$.id", v -> v.assertThat().isEqualTo(id(first)))
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("COMPLETED"));
        assertThat(retry.getResponse().getHeader("Location")).isEqualTo(first.getResponse().getHeader("Location"));
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("70.00");
        assertThat(accounts.balance(kofi)).isEqualByComparingTo("30.00");
        assertThat(transfersFrom(wallet)).isEqualTo(1);
    }

    @Test
    void theSameKeyForADifferentRequestIsRefused() {
        UUID wallet = accounts.newWallet(amaLogin, "100.00");
        UUID kofi = accounts.newWallet();
        UUID key = UUID.randomUUID();
        transfer(key, wallet, kofi, "30.00");

        assertThat(transfer(key, wallet, kofi, "31.00")).hasStatus(422).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("IDEMPOTENCY_KEY_REUSED"));
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("70.00");
        assertThat(transfersFrom(wallet)).isEqualTo(1);
    }

    @Test
    void aRefusedTransferIsReplayedAsTheSameRefusal() {
        UUID wallet = accounts.newWallet(amaLogin, "10.00");
        UUID kofi = accounts.newWallet();
        UUID key = UUID.randomUUID();

        MvcTestResult first = transfer(key, wallet, kofi, "25.00");
        MvcTestResult retry = transfer(key, wallet, kofi, "25.00");

        assertThat(first).hasStatus(422);
        assertThat(retry).hasStatus(422).hasHeader("Idempotent-Replayed", "true").bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("INSUFFICIENT_FUNDS"))
                .hasPathSatisfying("$.transferId", v -> v.assertThat().isEqualTo(transferId(first)));
    }

    @Test
    void keysBelongToOneCaller() {
        UUID key = UUID.randomUUID();
        UUID kofiLogin = UUID.randomUUID();
        UUID amaWallet = accounts.newWallet(amaLogin, "50.00");
        UUID kofiWallet = accounts.newWallet(kofiLogin, "50.00");
        UUID esi = accounts.newWallet();

        assertThat(transfer(ama, key, amaWallet, esi, "5.00")).hasStatus(201).doesNotContainHeader("Idempotent-Replayed");
        assertThat(transfer(TOKENS.customer(kofiLogin), key, kofiWallet, esi, "5.00")).hasStatus(201)
                .doesNotContainHeader("Idempotent-Replayed");
        assertThat(accounts.balance(esi)).isEqualByComparingTo("10.00");
    }

    @Test
    void anInvalidRequestStoresNoKeySoItCanBeFixedAndResent() {
        UUID wallet = accounts.newWallet(amaLogin, "50.00");
        UUID kofi = accounts.newWallet();
        UUID key = UUID.randomUUID();

        assertThat(transfer(key, wallet, kofi, "0")).hasStatus(400);
        assertThat(transfer(key, wallet, kofi, "5.00")).hasStatus(201).doesNotContainHeader("Idempotent-Replayed");
    }

    @Test
    void aKeyMustBeAUuid() {
        UUID wallet = accounts.newWallet(amaLogin, "50.00");

        assertThat(mvc.post().uri("/transfers").header("Authorization", "Bearer " + ama)
                .header("Idempotency-Key", "retry-1").contentType(MediaType.APPLICATION_JSON)
                .content(body(wallet, UUID.randomUUID(), "5.00")))
                .hasStatus(400).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("VALIDATION_FAILED"));
        assertThat(transfersFrom(wallet)).isZero();
    }

    @Test
    void aKeyWhoseTransferIsStillPendingIsInProgress() {
        UUID wallet = accounts.newWallet(amaLogin, "50.00");
        UUID kofi = accounts.newWallet();
        UUID key = UUID.randomUUID();
        UUID pending = storePendingTransferWithKey(key, wallet, kofi, "5.00");

        assertThat(transfer(key, wallet, kofi, "5.00")).hasStatus(409).hasHeader("Retry-After", "1")
                .hasHeader("Location", "/transfers/" + pending).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("IDEMPOTENCY_KEY_IN_PROGRESS"))
                .hasPathSatisfying("$.transferId", v -> v.assertThat().isEqualTo(pending.toString()));
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("50.00");
    }

    /** A request that finds the key held by an uncommitted transaction waits 2 s, then gets 409. */
    @Test
    void aKeyHeldByAnotherRequestIsInProgress() throws Exception {
        UUID wallet = accounts.newWallet(amaLogin, "50.00");
        UUID kofi = accounts.newWallet();
        UUID key = UUID.randomUUID();
        try (Connection other = dataSource.getConnection()) {
            other.setAutoCommit(false);
            insertTransferAndKey(other, UUID.randomUUID(), key, wallet, kofi, "5.00", "PENDING");

            long start = System.nanoTime();
            MvcTestResult result = transfer(key, wallet, kofi, "5.00");

            assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofSeconds(2));
            assertThat(result).hasStatus(409).hasHeader("Retry-After", "1").bodyJson()
                    .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("IDEMPOTENCY_KEY_IN_PROGRESS"));
            other.rollback();
        }
        assertThat(transfersFrom(wallet)).isZero();
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("50.00");
    }

    @Test
    void expiredKeysAreRemovedAndFreeTheirKey() throws Exception {
        UUID wallet = accounts.newWallet(amaLogin, "50.00");
        UUID kofi = accounts.newWallet();
        UUID key = UUID.randomUUID();
        try (Connection connection = dataSource.getConnection()) {
            // Used a day ago, for a different amount.
            insertTransferAndKey(connection, UUID.randomUUID(), key, wallet, kofi, "9.00", "COMPLETED",
                    Instant.now().minus(Duration.ofHours(25)));
        }

        assertThat(transfer(key, wallet, kofi, "5.00")).hasStatus(201).doesNotContainHeader("Idempotent-Replayed");

        UUID oldKey = UUID.randomUUID();
        try (Connection connection = dataSource.getConnection()) {
            insertTransferAndKey(connection, UUID.randomUUID(), oldKey, wallet, kofi, "1.00", "COMPLETED",
                    Instant.now().minus(Duration.ofHours(25)));
        }
        cleanup.removeExpired();
        assertThat(keyRows(oldKey)).isZero();
        assertThat(keyRows(key)).as("the live key stays").isEqualTo(1);
    }

    /** The story's test: 100 requests at once with one key make one transfer and one debit. */
    @Test
    void aHundredParallelRequestsWithOneKeyMakeOneTransfer() throws Exception {
        UUID wallet = accounts.newWallet(amaLogin, "1000.00");
        UUID kofi = accounts.newWallet();
        UUID key = UUID.randomUUID();
        List<Callable<MvcTestResult>> requests = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            requests.add(() -> transfer(key, wallet, kofi, "10.00"));
        }

        List<MvcTestResult> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(100)) {
            for (Future<MvcTestResult> result : pool.invokeAll(requests)) {
                results.add(result.get());
            }
        }

        assertThat(results).filteredOn(r -> r.getResponse().getStatus() == 201
                && r.getResponse().getHeader("Idempotent-Replayed") == null).hasSize(1);
        assertThat(results).allSatisfy(r -> assertThat(r.getResponse().getStatus()).isIn(201, 409));
        assertThat(transfersFrom(wallet)).isEqualTo(1);
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("990.00");
        assertThat(accounts.balance(kofi)).isEqualByComparingTo("10.00");
        assertThat(transfer(key, wallet, kofi, "10.00")).hasStatus(201).hasHeader("Idempotent-Replayed", "true");
    }

    private UUID storePendingTransferWithKey(UUID key, UUID source, UUID destination, String amount) {
        UUID id = UUID.randomUUID();
        try (Connection connection = dataSource.getConnection()) {
            insertTransferAndKey(connection, id, key, source, destination, amount, "PENDING");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return id;
    }

    private void insertTransferAndKey(Connection connection, UUID id, UUID key, UUID source, UUID destination,
                                      String amount, String status) throws Exception {
        insertTransferAndKey(connection, id, key, source, destination, amount, status, Instant.now());
    }

    private void insertTransferAndKey(Connection connection, UUID id, UUID key, UUID source, UUID destination,
                                      String amount, String status, Instant created) throws Exception {
        try (PreparedStatement transfer = connection.prepareStatement("""
                INSERT INTO transfer (id, source_account_id, destination, type, amount, status, narration)
                VALUES (?, ?, ?, 'WALLET', ?, ?, 'Test transfer')""");
             PreparedStatement idempotency = connection.prepareStatement("""
                INSERT INTO idempotency_key (caller, key, request_hash, transfer_id, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?)""")) {
            transfer.setObject(1, id);
            transfer.setObject(2, source);
            transfer.setString(3, destination.toString());
            transfer.setBigDecimal(4, new BigDecimal(amount));
            transfer.setString(5, status);
            transfer.executeUpdate();
            idempotency.setString(1, amaLogin.toString());
            idempotency.setObject(2, key);
            idempotency.setString(3, IdempotentRequest.walletTransfer(amaLogin.toString(), key, source, destination,
                    new BigDecimal(amount), "Test transfer").requestHash());
            idempotency.setObject(4, id);
            idempotency.setTimestamp(5, java.sql.Timestamp.from(created));
            idempotency.setTimestamp(6, java.sql.Timestamp.from(created.plus(Duration.ofHours(24))));
            idempotency.executeUpdate();
        }
    }

    private MvcTestResult transfer(UUID key, UUID source, UUID destination, String amount) {
        return transfer(ama, key, source, destination, amount);
    }

    private MvcTestResult transfer(String token, UUID key, UUID source, UUID destination, String amount) {
        return mvc.post().uri("/transfers")
                .header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", key.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(source, destination, amount))
                .exchange();
    }

    private static String body(UUID source, UUID destination, String amount) {
        return """
                {"sourceAccountId": "%s", "destinationAccountId": "%s", "amount": %s, "narration": "Test transfer"}"""
                .formatted(source, destination, amount);
    }

    private static String id(MvcTestResult result) {
        return com.jayway.jsonpath.JsonPath.read(new String(result.getResponse().getContentAsByteArray(), java.nio.charset.StandardCharsets.UTF_8), "$.id");
    }

    private static String transferId(MvcTestResult result) {
        return com.jayway.jsonpath.JsonPath.read(new String(result.getResponse().getContentAsByteArray(), java.nio.charset.StandardCharsets.UTF_8), "$.transferId");
    }

    private int transfersFrom(UUID wallet) {
        return jdbc.sql("SELECT count(*) FROM transfer WHERE source_account_id = ?").param(wallet)
                .query(Integer.class).single();
    }

    private int keyRows(UUID key) {
        return jdbc.sql("SELECT count(*) FROM idempotency_key WHERE key = ?").param(key).query(Integer.class).single();
    }
}
