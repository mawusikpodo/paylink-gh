package gh.paylink.transfer.rail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jayway.jsonpath.JsonPath;
import gh.paylink.transfer.AccountServiceApi;
import gh.paylink.transfer.Containers;
import gh.paylink.transfer.IntegrationTest;
import gh.paylink.transfer.MomoRail;
import gh.paylink.transfer.OutboxRows;
import gh.paylink.transfer.rail.momo.MomoWebhook;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.client.RestClient;

/**
 * #53: MoMo payouts against the real momo-simulator, account-service and auth-service. transfer-service
 * listens on a real port so the simulator's signed callbacks reach it. Same properties as
 * {@link IntegrationTest}, which this annotation replaces.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT, properties = {
        "server.address=127.0.0.1",
        "paylink.account-service.read-timeout=2s",
        "spring.config.import=",
        "spring.security.oauth2.client.registration.account-service.client-secret=" + Containers.TRANSFER_SERVICE_SECRET,
        "spring.security.oauth2.client.registration.momo.client-secret=" + Containers.TRANSFER_SERVICE_SECRET,
        "spring.security.oauth2.client.registration.ghipss.client-secret=" + Containers.TRANSFER_SERVICE_SECRET,
        "paylink.rails.momo.webhook-secret=" + Containers.MOMO_WEBHOOK_SECRET})
@AutoConfigureMockMvc
class MomoTransferIT extends IntegrationTest {

    private static final UUID MOMO_CLEARING = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @DynamicPropertySource
    static void momo(DynamicPropertyRegistry registry) {
        registry.add("server.port", () -> MomoRail.CALLBACK_PORT);
        registry.add("paylink.rails.momo.url", MomoRail::url);
    }

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private RailGuards guards;

    private final UUID amaLogin = UUID.randomUUID();
    private final String ama = TOKENS.customer(amaLogin);

    // The breaker belongs to the context, so it outlives a test: one that takes the rail down must not
    // leave it open for the next. The dispatch job (#73) sends waiting transfers ten at a time, so a
    // failing rail opens it within one round.
    @BeforeEach
    void closedBreaker() {
        guards.get("momo").breaker().reset();
    }

    @AfterEach
    void noFaults() {
        MomoRail.noFaults();
        guards.get("momo").breaker().reset();
    }

    @Test
    void aPayoutIsDebitedSentThenCompletedByTheSignedCallback() {
        UUID wallet = accounts.newWallet(amaLogin, "100.00");
        BigDecimalBalance clearing = new BigDecimalBalance(MOMO_CLEARING);

        MvcTestResult sent = momo(wallet, "0241234567", "30.00", null);

        assertThat(sent).hasStatus(202).bodyJson()
                .hasPathSatisfying("$.type", v -> v.assertThat().isEqualTo("MOMO"))
                .hasPathSatisfying("$.destination", v -> v.assertThat().isEqualTo("+233241234567"))
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("SENT"))
                .hasPathSatisfying("$.railReference", v -> v.assertThat().isNotNull());
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("70.00");
        assertThat(clearing.change()).isEqualByComparingTo("30.00");

        String id = json(sent, "$.id");
        awaitStatus(id, "COMPLETED");
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("70.00");
        assertThat(railStatus(id)).isEqualTo("SUCCESSFUL");
        assertThat(OutboxRows.statuses(jdbc, id)).containsExactly("PENDING", "DEBITED", "SENT", "COMPLETED");
    }

    @Test
    void aFailedPayoutIsReversedAndTheWalletCreditedBack() {
        MomoRail.faults("{\"rejectionRate\": 1}");
        UUID wallet = accounts.newWallet(amaLogin, "100.00");

        String id = json(momo(wallet, "+233241234567", "40.00", null), "$.id");

        MvcTestResult reversed = awaitStatus(id, "REVERSED");
        assertThat(reversed).bodyJson().hasPathSatisfying("$.railReason", v -> v.assertThat().isNotNull());
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("100.00");
        assertThat(OutboxRows.statuses(jdbc, id)).containsExactly("PENDING", "DEBITED", "SENT", "REVERSED");
    }

    @Test
    void duplicateCallbacksChangeNothing() {
        MomoRail.faults("{\"duplicateCallbackRate\": 1}");
        UUID wallet = accounts.newWallet(amaLogin, "100.00");
        MvcTestResult sent = momo(wallet, "+233241234567", "25.00", null);
        String id = json(sent, "$.id");
        String railReference = json(sent, "$.railReference");

        awaitStatus(id, "COMPLETED");
        // Delivered twice by the rail; once more by hand, then a contradicting one.
        assertThat(callback(id, railReference, "SUCCESSFUL", "25.00")).hasStatus(200);
        assertThat(callback(id, railReference, "FAILED", "25.00")).hasStatus(409).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("RAIL_RESULT_CONFLICT"));

        assertThat(get("/transfers/" + id)).bodyJson()
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("COMPLETED"));
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("75.00");
        assertThat(OutboxRows.statuses(jdbc, id)).as("no event for a duplicate callback")
                .containsExactly("PENDING", "DEBITED", "SENT", "COMPLETED");
    }

    @Test
    void callbacksMustBeSignedRecentAndForAKnownTransfer() {
        String body = callbackBody(UUID.randomUUID().toString(), UUID.randomUUID().toString(), "SUCCESSFUL", "1.00");
        long now = Instant.now().getEpochSecond();

        assertThat(postCallback(body, null)).hasStatus(401);
        assertThat(postCallback(body, MomoWebhook.sign("a-different-secret", now, body))).hasStatus(401);
        assertThat(postCallback(body, MomoWebhook.sign(Containers.MOMO_WEBHOOK_SECRET, now - 600, body))).hasStatus(401);
        assertThat(postCallback(body + " ", MomoWebhook.sign(Containers.MOMO_WEBHOOK_SECRET, now, body))).hasStatus(401);
        assertThat(postCallback(body, MomoWebhook.sign(Containers.MOMO_WEBHOOK_SECRET, now, body))).hasStatus(404)
                .bodyJson().hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("TRANSFER_NOT_FOUND"));
    }

    @Test
    void whileMomoIsDownThePayoutWaitsDebited() {
        MomoRail.faults("{\"failureRate\": 1}");
        UUID wallet = accounts.newWallet(amaLogin, "100.00");

        assertThat(momo(wallet, "+233241234567", "10.00", null)).hasStatus(202).bodyJson()
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("DEBITED"));
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("90.00");
    }

    /** The rail's reply is held past our 3 s read timeout, while its callback already finishes the payout. */
    @Test
    void aCallbackBeforeTheRailsReplyStillCompletesThePayout() {
        MomoRail.faults("{\"timeoutRate\": 1}");
        UUID wallet = accounts.newWallet(amaLogin, "100.00");

        MvcTestResult sent = momo(wallet, "+233241234567", "15.00", null);

        assertThat(sent).hasStatus(202);
        awaitStatus(json(sent, "$.id"), "COMPLETED");
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("85.00");
    }

    @Test
    void aRetryWithTheSameKeyPaysOutOnce() {
        UUID wallet = accounts.newWallet(amaLogin, "100.00");
        UUID key = UUID.randomUUID();

        MvcTestResult first = momo(wallet, "0241234567", "20.00", key);
        MvcTestResult retry = momo(wallet, "+233241234567", "20", key);

        assertThat(retry).hasStatus(202).hasHeader("Idempotent-Replayed", "true");
        String firstId = json(first, "$.id");
        String retryId = json(retry, "$.id");
        assertThat(retryId).isEqualTo(firstId);
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("80.00");
    }

    @Test
    void aMomoTransferNeedsAGhanaNumberAndNoWallet() {
        UUID wallet = accounts.newWallet(amaLogin, "100.00");

        assertThat(momo(wallet, "+2332412345", "1.00", null)).hasStatus(400).bodyJson()
                .hasPathSatisfying("$.errors[*].field", v -> v.assertThat().asArray().contains("destinationPhone"));
        assertThat(post("""
                {"type": "MOMO", "sourceAccountId": "%s", "destinationAccountId": "%s", "amount": 1}"""
                .formatted(wallet, UUID.randomUUID()), null)).hasStatus(400).bodyJson()
                .hasPathSatisfying("$.errors[*].field", v -> v.assertThat().asArray().contains("destinationGiven"));
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("100.00");
    }

    private MvcTestResult momo(UUID wallet, String phone, String amount, UUID key) {
        return post("""
                {"type": "MOMO", "sourceAccountId": "%s", "destinationPhone": "%s", "amount": %s, "narration": "Chop money"}"""
                .formatted(wallet, phone, amount), key);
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

    private MvcTestResult callback(String reference, String railReference, String status, String amount) {
        String body = callbackBody(reference, railReference, status, amount);
        return postCallback(body, MomoWebhook.sign(Containers.MOMO_WEBHOOK_SECRET, Instant.now().getEpochSecond(), body));
    }

    private MvcTestResult postCallback(String body, String signature) {
        var request = mvc.post().uri("/internal/rails/momo/callbacks").contentType(MediaType.APPLICATION_JSON).content(body);
        if (signature != null) {
            request = request.header(MomoWebhook.HEADER, signature);
        }
        return request.exchange();
    }

    private static String callbackBody(String reference, String railReference, String status, String amount) {
        return """
                {"reference":"%s","kind":"DISBURSEMENT","status":"%s","reason":null,"financialTransactionId":"%s",\
                "amount":"%s","currency":"GHS","settledAt":"%s"}""".formatted(reference, status, railReference, amount,
                Instant.now());
    }

    /** The disbursement as the rail itself reports it, asked with transfer-service's momo token. */
    private static String railStatus(String reference) {
        String token = AccountServiceApi.serviceToken("transfer-service", Containers.TRANSFER_SERVICE_SECRET, "momo");
        Map<?, ?> disbursement = RestClient.create(MomoRail.url()).get().uri("/disbursements/{ref}", reference)
                .headers(h -> h.setBearerAuth(token)).retrieve().body(Map.class);
        return String.valueOf(disbursement.get("status"));
    }

    private static <T> T json(MvcTestResult result, String path) {
        return JsonPath.read(new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8), path);
    }

    /** How much a shared account's balance moved since this was made; other tests use it too. */
    private final class BigDecimalBalance {
        private final UUID account;
        private final java.math.BigDecimal before;

        BigDecimalBalance(UUID account) {
            this.account = account;
            this.before = accounts.balance(account);
        }

        java.math.BigDecimal change() {
            return accounts.balance(account).subtract(before);
        }
    }
}
