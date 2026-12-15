package gh.paylink.transfer.rail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jayway.jsonpath.JsonPath;
import gh.paylink.transfer.GhipssRail;
import gh.paylink.transfer.IntegrationTest;
import gh.paylink.transfer.OutboxRows;
import gh.paylink.transfer.rail.ghipss.BankStatusJob;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** #54: bank transfers and name enquiry against the real ghipss-simulator, account-service and auth-service. */
@AutoConfigureMockMvc
class BankTransferIT extends IntegrationTest {

    /** Seeded in ghipss-simulator (V2__seed_banks.sql). */
    private static final String BANK = "300302";
    private static final String ACCOUNT = "2020000000014";
    private static final String CLOSED_BANK = "300301";
    private static final String CLOSED_ACCOUNT = "1010000000037";
    private static final UUID GHIPSS_CLEARING = UUID.fromString("00000000-0000-0000-0000-000000000003");

    @DynamicPropertySource
    static void ghipss(DynamicPropertyRegistry registry) {
        registry.add("paylink.rails.ghipss.url", GhipssRail::url);
        registry.add("paylink.rails.ghipss.poll-interval", () -> "500ms");
    }

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private BankStatusJob statusJob;

    @Autowired
    private RailGuards guards;

    private final UUID amaLogin = UUID.randomUUID();
    private final String ama = TOKENS.customer(amaLogin);

    // The breaker belongs to the context, so it outlives a test: one that takes the rail down must not
    // leave it open for the next (#118). The dispatch job (#73) sends waiting transfers five at a time,
    // so a failing rail opens it within one round.
    @BeforeEach
    void closedBreaker() {
        guards.get("ghipss").breaker().reset();
    }

    @AfterEach
    void noFaults() {
        GhipssRail.noFaults();
        guards.get("ghipss").breaker().reset();
    }

    @Test
    void nameEnquiryShowsWhoseAccountItIs() {
        assertThat(get("/banks/" + BANK + "/accounts/" + ACCOUNT)).hasStatusOk().bodyJson()
                .hasPathSatisfying("$.accountName", v -> v.assertThat().isEqualTo("Akosua Owusu"))
                .hasPathSatisfying("$.bankName", v -> v.assertThat().isEqualTo("Ashanti Savings Bank"))
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("ACTIVE"));
        assertThat(get("/banks/" + CLOSED_BANK + "/accounts/" + CLOSED_ACCOUNT)).hasStatusOk().bodyJson()
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("CLOSED"));
        assertThat(get("/banks/" + BANK + "/accounts/9999999999999")).hasStatus(404).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("ACCOUNT_NOT_FOUND"));
        assertThat(get("/banks/30A302/accounts/12")).hasStatus(400).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("VALIDATION_FAILED"));
    }

    @Test
    void nameEnquiryWhileGhipssIsDownIs503() {
        GhipssRail.faults("{\"failureRate\": 1}");

        assertThat(get("/banks/" + BANK + "/accounts/" + ACCOUNT)).hasStatus(503).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("RAIL_UNAVAILABLE"));
    }

    @Test
    void aBankTransferIsDebitedSentThenSettledByTheStatusJob() {
        UUID wallet = accounts.newWallet(amaLogin, "500.00");
        BigDecimal clearingBefore = accounts.balance(GHIPSS_CLEARING);

        MvcTestResult sent = bank(wallet, BANK, ACCOUNT, "150.00", null);

        assertThat(sent).hasStatus(202).bodyJson()
                .hasPathSatisfying("$.type", v -> v.assertThat().isEqualTo("BANK"))
                .hasPathSatisfying("$.destination", v -> v.assertThat().isEqualTo(BANK + ":" + ACCOUNT))
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("SENT"))
                .hasPathSatisfying("$.railReference", v -> v.assertThat().isNotNull());
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("350.00");
        assertThat(accounts.balance(GHIPSS_CLEARING).subtract(clearingBefore)).isEqualByComparingTo("150.00");
        awaitStatus(json(sent, "$.id"), "COMPLETED");
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("350.00");
        assertThat(OutboxRows.statuses(jdbc, json(sent, "$.id"))).containsExactly("PENDING", "DEBITED", "SENT", "COMPLETED");
    }

    @Test
    void aRejectedBankTransferIsReversedOnceEvenIfCheckedAgain() {
        GhipssRail.faults("{\"rejectionRate\": 1}");
        UUID wallet = accounts.newWallet(amaLogin, "100.00");

        String id = json(bank(wallet, BANK, ACCOUNT, "60.00", null), "$.id");

        assertThat(awaitStatus(id, "REVERSED")).bodyJson()
                .hasPathSatisfying("$.railReason", v -> v.assertThat().isEqualTo("BENEFICIARY_BANK_DECLINED"));
        statusJob.checkSentTransfers();
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("100.00");
        assertThat(OutboxRows.statuses(jdbc, id)).as("reversed once, so one REVERSED event")
                .containsExactly("PENDING", "DEBITED", "SENT", "REVERSED");
    }

    @Test
    void aClosedOrUnknownAccountIsRefusedAndTheWalletCreditedBackAtOnce() {
        UUID wallet = accounts.newWallet(amaLogin, "100.00");

        MvcTestResult closed = bank(wallet, CLOSED_BANK, CLOSED_ACCOUNT, "20.00", null);
        assertThat(closed).hasStatus(202).bodyJson()
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("REVERSED"))
                .hasPathSatisfying("$.railReason", v -> v.assertThat().isEqualTo("ACCOUNT_NOT_ACTIVE"));
        assertThat(OutboxRows.statuses(jdbc, json(closed, "$.id"))).containsExactly("PENDING", "DEBITED", "REVERSED");
        assertThat(bank(wallet, BANK, "9999999999999", "20.00", null)).hasStatus(202).bodyJson()
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("REVERSED"))
                .hasPathSatisfying("$.railReason", v -> v.assertThat().isEqualTo("ACCOUNT_NOT_FOUND"));
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("100.00");
    }

    @Test
    void whileGhipssIsDownTheTransferWaitsDebited() {
        GhipssRail.faults("{\"failureRate\": 1}");
        UUID wallet = accounts.newWallet(amaLogin, "100.00");

        assertThat(bank(wallet, BANK, ACCOUNT, "10.00", null)).hasStatus(202).bodyJson()
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("DEBITED"));
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("90.00");
    }

    @Test
    void aRetryWithTheSameKeySendsOnce() {
        UUID wallet = accounts.newWallet(amaLogin, "100.00");
        UUID key = UUID.randomUUID();

        MvcTestResult first = bank(wallet, BANK, ACCOUNT, "30.00", key);
        MvcTestResult retry = bank(wallet, BANK, ACCOUNT, "30", key);

        assertThat(retry).hasStatus(202).hasHeader("Idempotent-Replayed", "true");
        String firstId = json(first, "$.id");
        String retryId = json(retry, "$.id");
        assertThat(retryId).isEqualTo(firstId);
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("70.00");
    }

    @Test
    void aBankTransferNeedsBothBankCodeAndAccountNumber() {
        UUID wallet = accounts.newWallet(amaLogin, "100.00");

        assertThat(post("""
                {"type": "BANK", "sourceAccountId": "%s", "destinationBankCode": "%s", "amount": 1}"""
                .formatted(wallet, BANK), null)).hasStatus(400).bodyJson()
                .hasPathSatisfying("$.errors[*].field", v -> v.assertThat().asArray().contains("destinationGiven"));
        assertThat(bank(wallet, "3003", "12ab", "1.00", null)).hasStatus(400).bodyJson()
                .hasPathSatisfying("$.errors[*].field", v -> v.assertThat().asArray()
                        .contains("destinationBankCode", "destinationAccountNumber"));
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("100.00");
    }

    private MvcTestResult bank(UUID wallet, String bankCode, String accountNumber, String amount, UUID key) {
        return post("""
                {"type": "BANK", "sourceAccountId": "%s", "destinationBankCode": "%s",
                 "destinationAccountNumber": "%s", "amount": %s, "narration": "School fees"}"""
                .formatted(wallet, bankCode, accountNumber, amount), key);
    }

    private MvcTestResult post(String body, UUID key) {
        var request = mvc.post().uri("/transfers").header("Authorization", "Bearer " + ama)
                .contentType(MediaType.APPLICATION_JSON).content(body);
        if (key != null) {
            request = request.header("Idempotency-Key", key.toString());
        }
        return request.exchange();
    }

    private MvcTestResult get(String path) {
        return mvc.get().uri(path).header("Authorization", "Bearer " + ama).exchange();
    }

    private MvcTestResult awaitStatus(String id, String status) {
        return await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(250))
                .until(() -> get("/transfers/" + id), r -> status.equals(json(r, "$.status")));
    }

    private static <T> T json(MvcTestResult result, String path) {
        return JsonPath.read(new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8), path);
    }
}
