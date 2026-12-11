package gh.paylink.simulator.momo.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import gh.paylink.simulator.momo.CallbackReceiver.Received;
import gh.paylink.simulator.momo.IntegrationTest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** #50: the operator's API, settlement and signed callbacks, without faults. */
class PaymentApiIT extends IntegrationTest {

    @Autowired
    JdbcClient jdbc;

    @Test
    void aDisbursementSettlesAndIsReportedByASignedCallback() throws Exception {
        String reference = newReference();

        HttpResponse<String> accepted = post("/disbursements", CLIENT, payment(reference, newMsisdn(), "150.00"));

        assertThat(accepted.statusCode()).isEqualTo(202);
        assertThat(accepted.headers().firstValue("Location")).hasValue("/disbursements/" + reference);
        assertThat((String) json(accepted, "$.status")).isEqualTo("PENDING");
        String transactionId = json(accepted, "$.financialTransactionId");

        Received callback = awaitCallbacks(reference, 1).getFirst();
        assertThat(callback.body())
                .contains("\"reference\":\"" + reference + "\"", "\"kind\":\"DISBURSEMENT\"", "\"status\":\"SUCCESSFUL\"",
                        "\"amount\":\"150.00\"", "\"currency\":\"GHS\"", "\"financialTransactionId\":\"" + transactionId + "\"");
        assertSignedWithTheSecret(callback);

        HttpResponse<String> status = get("/disbursements/" + reference, CLIENT);
        assertThat(status.statusCode()).isEqualTo(200);
        assertThat((String) json(status, "$.status")).isEqualTo("SUCCESSFUL");
        assertThat((String) json(status, "$.settledAt")).isNotNull();
    }

    @Test
    void aCollectionSettlesTheSameWay() throws Exception {
        String reference = newReference();

        assertThat(post("/collections", CLIENT, payment(reference, newMsisdn(), "20")).statusCode()).isEqualTo(202);

        assertThat(awaitCallbacks(reference, 1).getFirst().body()).contains("\"kind\":\"COLLECTION\"", "\"status\":\"SUCCESSFUL\"");
        assertThat((String) json(get("/collections/" + reference, CLIENT), "$.status")).isEqualTo("SUCCESSFUL");
    }

    @Test
    void aRepeatedReferenceGetsTheFirstTransactionAndOnePayout() throws Exception {
        String reference = newReference();
        String msisdn = newMsisdn();
        HttpResponse<String> first = post("/disbursements", CLIENT, payment(reference, msisdn, "75.50"));

        HttpResponse<String> again = post("/disbursements", CLIENT, payment(reference, msisdn, "75.5"));

        assertThat(again.statusCode()).isEqualTo(200);
        assertThat((String) json(again, "$.financialTransactionId")).isEqualTo(json(first, "$.financialTransactionId"));
        awaitCallbacks(reference, 1);
        HttpResponse<String> afterSettling = post("/disbursements", CLIENT, payment(reference, msisdn, "75.50"));
        assertThat((String) json(afterSettling, "$.status")).isEqualTo("SUCCESSFUL");
        Thread.sleep(500); // several job runs: still one callback
        assertThat(CALLBACKS.callbacksFor(reference)).hasSize(1);
        assertThat(rows(reference)).isEqualTo(1);
    }

    @Test
    void aReferenceUsedForSomethingElseIsRefused() throws Exception {
        String reference = newReference();
        String msisdn = newMsisdn();
        post("/disbursements", CLIENT, payment(reference, msisdn, "10.00"));

        HttpResponse<String> otherAmount = post("/disbursements", CLIENT, payment(reference, msisdn, "11.00"));
        HttpResponse<String> otherNumber = post("/disbursements", CLIENT, payment(reference, newMsisdn(), "10.00"));

        assertThat(otherAmount.statusCode()).isEqualTo(422);
        assertThat((String) json(otherAmount, "$.code")).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(otherNumber.statusCode()).isEqualTo(422);
        assertThat(rows(reference)).isEqualTo(1);
    }

    @Test
    void referencesBelongToOneClientAndOneKind() throws Exception {
        String reference = newReference();
        String otherClient = TOKENS.service("another-client", "momo");

        assertThat(post("/disbursements", CLIENT, payment(reference, newMsisdn(), "5")).statusCode()).isEqualTo(202);
        assertThat(post("/collections", CLIENT, payment(reference, newMsisdn(), "5")).statusCode()).isEqualTo(202);
        assertThat(post("/disbursements", otherClient, payment(reference, newMsisdn(), "5")).statusCode()).isEqualTo(202);

        assertThat(rows(reference)).isEqualTo(3);
        assertThat(get("/disbursements/" + reference, TOKENS.service("third-client", "momo")).statusCode()).isEqualTo(404);
    }

    @Test
    void parallelRequestsWithOneReferenceCreateOneTransaction() throws Exception {
        String reference = newReference();
        String body = payment(reference, newMsisdn(), "300.00");
        List<Callable<HttpResponse<String>>> requests = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            requests.add(() -> post("/disbursements", CLIENT, body));
        }

        List<HttpResponse<String>> responses = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(20)) {
            for (Future<HttpResponse<String>> response : pool.invokeAll(requests)) {
                responses.add(response.get());
            }
        }

        assertThat(responses).filteredOn(r -> r.statusCode() == 202).hasSize(1);
        assertThat(responses).filteredOn(r -> r.statusCode() == 200).hasSize(19);
        assertThat(responses).extracting(r -> (String) json(r, "$.financialTransactionId")).containsOnly(
                (String) json(responses.getFirst(), "$.financialTransactionId"));
        assertThat(rows(reference)).isEqualTo(1);
        awaitCallbacks(reference, 1);
    }

    @Test
    void invalidRequestsAreRefusedWithEveryProblem() throws Exception {
        HttpResponse<String> response = post("/disbursements", CLIENT, """
                {"reference": "has spaces", "msisdn": "0241234567", "amount": 1.234, "currency": "USD"}""");

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat((String) json(response, "$.code")).isEqualTo("VALIDATION_FAILED");
        assertThat((List<String>) json(response, "$.errors[*].field"))
                .containsExactlyInAnyOrder("reference", "msisdn", "amount", "currency");
        assertThat(post("/disbursements", CLIENT, payment(newReference(), newMsisdn(), "0")).statusCode()).isEqualTo(400);
    }

    @Test
    void anUnknownReferenceIsNotFound() throws Exception {
        HttpResponse<String> response = get("/disbursements/" + newReference(), CLIENT);

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat((String) json(response, "$.code")).isEqualTo("RESOURCE_NOT_FOUND");
    }

    @Test
    void callsNeedATokenWithTheMomoScope() throws Exception {
        String body = payment(newReference(), newMsisdn(), "1");

        assertThat(post("/disbursements", null, body).statusCode()).isEqualTo(401);
        assertThat(post("/disbursements", TOKENS.service("transfer-service", "internal.postings"), body).statusCode()).isEqualTo(403);
        assertThat(post("/disbursements", TOKENS.customer(UUID.randomUUID()), body).statusCode()).isEqualTo(403);
        assertThat(get("/collections/" + newReference(), TOKENS.admin(UUID.randomUUID())).statusCode()).isEqualTo(403);
    }

    /** Keeps docs/api/momo-simulator.yaml in step with the code; CI fails if it is not committed. */
    @Test
    void exportOpenApiSpec() throws Exception {
        HttpResponse<String> spec = get("/v3/api-docs.yaml", null);
        assertThat(spec.statusCode()).isEqualTo(200);
        String yaml = spec.body().replaceAll("(?m)^servers:\\n(?:[ -].*\\n)*", "");
        assertThat(yaml).contains("/disbursements", "/collections/{reference}", "X-Momo-Signature", "bearerToken");
        Path target = Path.of("../../docs/api/momo-simulator.yaml");
        Files.createDirectories(target.getParent());
        Files.writeString(target, yaml, StandardCharsets.UTF_8);
    }

    private List<Received> awaitCallbacks(String reference, int count) {
        return await().atMost(Duration.ofSeconds(10))
                .until(() -> CALLBACKS.callbacksFor(reference), callbacks -> callbacks.size() >= count);
    }

    private int rows(String reference) {
        return jdbc.sql("SELECT count(*) FROM momo_transaction WHERE reference = ?").param(reference).query(Integer.class).single();
    }

    /** Checks the header the way a receiver would: recompute over "t.body" and compare; t is recent. */
    static void assertSignedWithTheSecret(Received callback) throws Exception {
        assertThat(callback.signature()).matches("t=\\d+,v1=[0-9a-f]{64}");
        String t = callback.signature().substring(2, callback.signature().indexOf(','));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String expected = HexFormat.of().formatHex(mac.doFinal((t + "." + callback.body()).getBytes(StandardCharsets.UTF_8)));
        assertThat(callback.signature()).endsWith(",v1=" + expected);
        assertThat(Instant.ofEpochSecond(Long.parseLong(t))).isBetween(Instant.now().minusSeconds(60), Instant.now().plusSeconds(5));
    }
}
