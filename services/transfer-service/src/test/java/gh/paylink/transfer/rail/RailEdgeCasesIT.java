package gh.paylink.transfer.rail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import gh.paylink.transfer.IntegrationTest;
import gh.paylink.transfer.domain.Transfer;
import gh.paylink.transfer.domain.TransferStatus;
import gh.paylink.transfer.service.TransferService;
import gh.paylink.transfer.service.TransferService.ReconcileOutcome;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/**
 * #79: the rails answering in ways the simulators never do. WireMock stands in for MoMo and GhIPSS,
 * stubbed per test through its admin API (so WireMock's Jetty stays off the classpath, ADR 005).
 * Every case ends in a state the jobs know how to finish (DEBITED: sent again; SENT: asked again,
 * flagged in time; REVERSED: once), and the wallet is debited exactly once.
 *
 * <p>The dispatch, status and reconciliation jobs are slowed to an hour here: each test runs the
 * step it is about by hand.
 */
@AutoConfigureMockMvc
class RailEdgeCasesIT extends IntegrationTest {

    static final GenericContainer<?> WIREMOCK = new GenericContainer<>("wiremock/wiremock:3.13.2-3")
            .withCommand("--disable-banner")
            .withExposedPorts(8080)
            .waitingFor(Wait.forHttp("/__admin/health").forStatusCode(200));

    static {
        WIREMOCK.start();
    }

    private static final UUID MOMO_CLEARING = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID GHIPSS_CLEARING = UUID.fromString("00000000-0000-0000-0000-000000000003");
    private static final Duration FLAG_AFTER = Duration.ofMinutes(30);

    @DynamicPropertySource
    static void rails(DynamicPropertyRegistry registry) {
        registry.add("paylink.rails.momo.url", () -> wiremock() + "/momo");
        registry.add("paylink.rails.ghipss.url", () -> wiremock() + "/ghipss");
        registry.add("paylink.resilience.rails.momo.time-limit", () -> "1s");
        registry.add("paylink.resilience.rails.ghipss.time-limit", () -> "1s");
        registry.add("paylink.resilience.dispatch-interval", () -> "1h");
        registry.add("paylink.rails.ghipss.poll-interval", () -> "1h");
        registry.add("paylink.reconciliation.interval", () -> "1h");
    }

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private TransferService service;

    @Autowired
    private RailGuards guards;

    private final UUID amaLogin = UUID.randomUUID();
    private final String ama = TOKENS.customer(amaLogin);

    @BeforeEach
    void reset() {
        admin().post().uri("/__admin/reset").retrieve().toBodilessEntity();
        // A run of bad answers opens a breaker; each case starts with the rail trusted again.
        guards.get("momo").breaker().reset();
        guards.get("ghipss").breaker().reset();
    }

    // MoMo: the payout request

    @Test
    void momoAcceptingWithUnreadableJsonLeavesThePayoutDebitedThenTheResendCompletesIt() {
        stub("POST", "/momo/disbursements", 202, "{\"financialTransactionId\": ");
        Wallet wallet = new Wallet(MOMO_CLEARING);

        String id = momo(wallet.id, "50.00");

        assertThat(status(id)).isEqualTo(TransferStatus.DEBITED);
        assertThat(sends("/momo/disbursements", id)).as("retried: unclear, not refused").isEqualTo(3);
        // The rail did take it: the resend with the same reference gets its record back.
        stub("POST", "/momo/disbursements", 200, momoAccepted());
        assertThat(service.dispatch(UUID.fromString(id))).isEqualTo(TransferStatus.SENT);
        assertThat(service.get(UUID.fromString(id)).getRailReference()).isEqualTo(RAIL_ID.toString());
        wallet.debitedOnce("50.00");
    }

    @Test
    void momoAcceptingWithoutItsIdIsNotTakenAsSent() {
        stub("POST", "/momo/disbursements", 202, """
                {"reference": "{{jsonPath request.body '$.reference'}}", "status": "PENDING"}""");
        Wallet wallet = new Wallet(MOMO_CLEARING);

        String id = momo(wallet.id, "50.00");

        // Stored as SENT with no rail id, its real callback would not match it.
        assertThat(status(id)).isEqualTo(TransferStatus.DEBITED);
        assertThat(service.get(UUID.fromString(id)).getRailReference()).isNull();
        wallet.debitedOnce("50.00");
    }

    @Test
    void momoAcceptingAnotherReferenceIsNotTakenAsSent() {
        stub("POST", "/momo/disbursements", 202, """
                {"financialTransactionId": "%s", "reference": "%s", "status": "PENDING"}"""
                .formatted(RAIL_ID, UUID.randomUUID()));
        Wallet wallet = new Wallet(MOMO_CLEARING);

        String id = momo(wallet.id, "50.00");

        assertThat(status(id)).isEqualTo(TransferStatus.DEBITED);
        wallet.debitedOnce("50.00");
    }

    @Test
    void momoAnswering200WithAProblemIsNeitherSentNorReversed() {
        // 200 means accepted; a problem body says otherwise. Unclear: the money may be out, so no reversal.
        stub("POST", "/momo/disbursements", 200, """
                {"type": "about:blank", "title": "Unprocessable", "status": 422, "code": "PAYEE_NOT_FOUND"}""");
        Wallet wallet = new Wallet(MOMO_CLEARING);

        String id = momo(wallet.id, "50.00");

        assertThat(status(id)).isEqualTo(TransferStatus.DEBITED);
        wallet.debitedOnce("50.00");
    }

    @Test
    void momoRefusingWithAnUnreadableBodyIsStillARefusal() {
        stubWithType("POST", "/momo/disbursements", 422, "text/html", "<html><body>Bad request</body></html>");
        Wallet wallet = new Wallet(MOMO_CLEARING);

        String id = momo(wallet.id, "50.00");

        // A 4xx is a refusal whatever its body: reversed once, not sent again forever.
        assertThat(status(id)).isEqualTo(TransferStatus.REVERSED);
        assertThat(service.get(UUID.fromString(id)).getRailReason()).isEqualTo("MOMO_REFUSED");
        assertThat(sends("/momo/disbursements", id)).isEqualTo(1);
        wallet.unchanged();
    }

    @Test
    void momoStallingAfterTheHeadersIsAbandonedAtTheTimeLimit() {
        stubRaw("POST", "/momo/disbursements", """
                {"status": 202, "body": %s, "headers": {"Content-Type": "application/json"},
                 "transformers": ["response-template"],
                 "chunkedDribbleDelay": {"numberOfChunks": 5, "totalDuration": 5000}}""".formatted(quoted(momoAccepted())));
        Wallet wallet = new Wallet(MOMO_CLEARING);

        long start = System.nanoTime();
        String id = momo(wallet.id, "50.00");

        assertThat(Duration.ofNanos(System.nanoTime() - start)).as("three 1 s attempts, not three 5 s bodies")
                .isLessThan(Duration.ofSeconds(8));
        assertThat(status(id)).isEqualTo(TransferStatus.DEBITED);
        wallet.debitedOnce("50.00");
    }

    @Test
    void momoResettingTheConnectionLeavesThePayoutDebited() {
        stubRaw("POST", "/momo/disbursements", "{\"fault\": \"CONNECTION_RESET_BY_PEER\"}");
        Wallet wallet = new Wallet(MOMO_CLEARING);

        String id = momo(wallet.id, "50.00");

        assertThat(status(id)).isEqualTo(TransferStatus.DEBITED);
        assertThat(sends("/momo/disbursements", id)).isEqualTo(3);
        wallet.debitedOnce("50.00");
    }

    // MoMo: asking about a SENT payout (reconciliation, #58)

    @Test
    void aMomoStatusWithoutAStatusIsNoAnswer() {
        UUID id = momoSent();
        stub("GET", "/momo/disbursements/" + id, 200, """
                {"financialTransactionId": "%s", "reference": "%s"}""".formatted(RAIL_ID, id));

        assertThat(service.reconcileSent(id, FLAG_AFTER, Instant.now())).isEqualTo(ReconcileOutcome.WAITING);
        assertThat(service.get(id).getStatus()).isEqualTo(TransferStatus.SENT);
    }

    @Test
    void aMomoStatusItDoesNotKnowWaitsThenGoesToAPerson() {
        UUID id = momoSent();
        stub("GET", "/momo/disbursements/" + id, 200, """
                {"financialTransactionId": "%s", "reference": "%s", "status": "ON_HOLD"}""".formatted(RAIL_ID, id));

        assertThat(service.reconcileSent(id, FLAG_AFTER, Instant.now())).isEqualTo(ReconcileOutcome.WAITING);
        assertThat(service.reconcileSent(id, FLAG_AFTER, Instant.now().plus(FLAG_AFTER).plusSeconds(60)))
                .isEqualTo(ReconcileOutcome.FLAGGED);
        Transfer flagged = service.get(id);
        assertThat(flagged.getStatus()).as("never reversed on a guess").isEqualTo(TransferStatus.SENT);
        assertThat(flagged.getFlagReason()).isEqualTo("NO_RAIL_RESULT");
    }

    @Test
    void aMomoStatusThatCannotBeReadOrResetsIsNoAnswer() {
        UUID id = momoSent();
        stub("GET", "/momo/disbursements/" + id, 200, "not json");
        assertThat(service.reconcileSent(id, FLAG_AFTER, Instant.now())).isEqualTo(ReconcileOutcome.WAITING);

        stubRaw("GET", "/momo/disbursements/" + id, "{\"fault\": \"CONNECTION_RESET_BY_PEER\"}");
        assertThat(service.reconcileSent(id, FLAG_AFTER, Instant.now())).isEqualTo(ReconcileOutcome.WAITING);
        assertThat(service.get(id).getStatus()).isEqualTo(TransferStatus.SENT);
    }

    // GhIPSS: sending, and the status job

    @Test
    void ghipssAcceptingWithoutASessionIdIsNotTakenAsSent() {
        stub("POST", "/ghipss/transfers", 202, """
                {"reference": "{{jsonPath request.body '$.reference'}}", "status": "PROCESSING"}""");
        Wallet wallet = new Wallet(GHIPSS_CLEARING);

        String id = bank(wallet.id, "50.00");

        assertThat(status(id)).isEqualTo(TransferStatus.DEBITED);
        assertThat(service.get(UUID.fromString(id)).getRailReference()).isNull();
        wallet.debitedOnce("50.00");
    }

    @Test
    void ghipssUnreadableAnswersAndResetsLeaveTheTransferDebited() {
        Wallet wallet = new Wallet(GHIPSS_CLEARING);
        stub("POST", "/ghipss/transfers", 202, "{\"sessionId\": [");
        String unreadable = bank(wallet.id, "20.00");
        stubRaw("POST", "/ghipss/transfers", "{\"fault\": \"CONNECTION_RESET_BY_PEER\"}");
        String reset = bank(wallet.id, "30.00");

        assertThat(status(unreadable)).isEqualTo(TransferStatus.DEBITED);
        assertThat(status(reset)).isEqualTo(TransferStatus.DEBITED);
        wallet.debitedOnce("50.00");
    }

    @Test
    void ghipssRefusingWithAnUnreadableBodyIsStillARefusal() {
        stubWithType("POST", "/ghipss/transfers", 422, "text/plain", "account closed");
        Wallet wallet = new Wallet(GHIPSS_CLEARING);

        String id = bank(wallet.id, "50.00");

        assertThat(status(id)).isEqualTo(TransferStatus.REVERSED);
        assertThat(service.get(UUID.fromString(id)).getRailReason()).isEqualTo("GHIPSS_REFUSED");
        wallet.unchanged();
    }

    @Test
    void theStatusJobLeavesABankTransferSentWhenGhipssAnswersOddly() {
        UUID id = bankSent();

        // Unknown status: not settled, not rejected. Reconciliation flags it if it never changes.
        stub("GET", "/ghipss/transfers/" + id, 200,
                "{\"sessionId\": \"%s\", \"reference\": \"%s\", \"status\": \"ON_HOLD\"}".formatted(RAIL_ID, id));
        service.checkBankTransfer(id);
        assertThat(service.get(id).getStatus()).isEqualTo(TransferStatus.SENT);

        // No status, or a body that can't be read: no answer. The job logs it and asks next round.
        for (String body : new String[] {
                "{\"sessionId\": \"%s\", \"reference\": \"%s\"}".formatted(RAIL_ID, id), "{\"sessionId\": "}) {
            stub("GET", "/ghipss/transfers/" + id, 200, body);
            assertThatExceptionOfType(RailUnavailableException.class).as("after %s", body)
                    .isThrownBy(() -> service.checkBankTransfer(id));
            assertThat(service.get(id).getStatus()).isEqualTo(TransferStatus.SENT);
        }
    }

    // Helpers

    private static final UUID RAIL_ID = UUID.fromString("7b0c1f3e-5a2d-4c8e-9f61-0a1b2c3d4e5f");

    private static String momoAccepted() {
        return """
                {"financialTransactionId": "%s", "reference": "{{jsonPath request.body '$.reference'}}", "status": "PENDING"}"""
                .formatted(RAIL_ID);
    }

    /** A MoMo payout the rail took normally: SENT, with {@link #RAIL_ID}. */
    private UUID momoSent() {
        stub("POST", "/momo/disbursements", 202, momoAccepted());
        String id = momo(accounts.newWallet(amaLogin, "100.00"), "50.00");
        assertThat(status(id)).isEqualTo(TransferStatus.SENT);
        return UUID.fromString(id);
    }

    private UUID bankSent() {
        stub("POST", "/ghipss/transfers", 202, """
                {"sessionId": "%s", "reference": "{{jsonPath request.body '$.reference'}}", "status": "PROCESSING"}"""
                .formatted(RAIL_ID));
        String id = bank(accounts.newWallet(amaLogin, "100.00"), "50.00");
        assertThat(status(id)).isEqualTo(TransferStatus.SENT);
        return UUID.fromString(id);
    }

    private String momo(UUID wallet, String amount) {
        return post("""
                {"type": "MOMO", "sourceAccountId": "%s", "destinationPhone": "0241234567", "amount": %s,
                 "narration": "Edge case"}""".formatted(wallet, amount));
    }

    private String bank(UUID wallet, String amount) {
        return post("""
                {"type": "BANK", "sourceAccountId": "%s", "destinationBankCode": "300303",
                 "destinationAccountNumber": "0123456789", "amount": %s, "narration": "Edge case"}"""
                .formatted(wallet, amount));
    }

    private String post(String body) {
        MvcTestResult result = mvc.post().uri("/transfers").header("Authorization", "Bearer " + ama)
                .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
        assertThat(result).hasStatus(202);
        return JSON.readTree(result.getResponse().getContentAsByteArray()).get("id").asString();
    }

    private TransferStatus status(String id) {
        return service.get(UUID.fromString(id)).getStatus();
    }

    private static final tools.jackson.databind.json.JsonMapper JSON = tools.jackson.databind.json.JsonMapper.builder()
            .build();

    private static void stub(String method, String url, int status, String body) {
        stubWithType(method, url, status, "application/json", body);
    }

    private static void stubWithType(String method, String url, int status, String contentType, String body) {
        stubRaw(method, url, """
                {"status": %d, "body": %s, "headers": {"Content-Type": "%s"}, "transformers": ["response-template"]}"""
                .formatted(status, quoted(body), contentType));
    }

    private static void stubRaw(String method, String url, String response) {
        admin().post().uri("/__admin/mappings").contentType(MediaType.APPLICATION_JSON).body("""
                {"request": {"method": "%s", "url": "%s"}, "response": %s}""".formatted(method, url, response))
                .retrieve().toBodilessEntity();
    }

    /** How many times this transfer was sent to {@code url}. */
    private static int sends(String url, String reference) {
        String count = admin().post().uri("/__admin/requests/count").contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {"method": "POST", "url": "%s", "bodyPatterns": [{"matchesJsonPath": "$[?(@.reference == '%s')]"}]}"""
                        .formatted(url, reference))
                .retrieve().body(String.class);
        return JSON.readTree(count).get("count").asInt();
    }

    private static String quoted(String text) {
        return JSON.writeValueAsString(text);
    }

    private static String wiremock() {
        return "http://" + WIREMOCK.getHost() + ":" + WIREMOCK.getMappedPort(8080);
    }

    private static RestClient admin() {
        return RestClient.create(wiremock());
    }

    /** A wallet with GHS 100 and the clearing account its rail debits into, watched for double debits. */
    private final class Wallet {
        final UUID id = accounts.newWallet(amaLogin, "100.00");
        private final UUID clearing;
        private final BigDecimal clearingBefore;

        Wallet(UUID clearing) {
            this.clearing = clearing;
            this.clearingBefore = accounts.balance(clearing);
        }

        void debitedOnce(String amount) {
            assertThat(accounts.balance(id)).isEqualByComparingTo(new BigDecimal("100.00").subtract(new BigDecimal(amount)));
            assertThat(accounts.balance(clearing).subtract(clearingBefore)).isEqualByComparingTo(amount);
        }

        void unchanged() {
            assertThat(accounts.balance(id)).isEqualByComparingTo("100.00");
            assertThat(accounts.balance(clearing)).isEqualByComparingTo(clearingBefore);
        }
    }
}
