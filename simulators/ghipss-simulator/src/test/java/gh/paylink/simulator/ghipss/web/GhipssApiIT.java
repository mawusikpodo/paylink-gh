package gh.paylink.simulator.ghipss.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import gh.paylink.simulator.ghipss.IntegrationTest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** #51: name enquiry, transfers accepted once per reference, settlement followed by status queries. */
class GhipssApiIT extends IntegrationTest {

    @Autowired
    JdbcClient jdbc;

    @Test
    void nameEnquiryNamesTheHolder() throws Exception {
        HttpResponse<String> response = get("/accounts/" + BANK + "/" + ACCOUNT, CLIENT);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"bankName\":\"Ashanti Savings Bank\"", "\"accountName\":\"Akosua Owusu\"",
                "\"status\":\"ACTIVE\"");
        assertThat((String) json(get("/accounts/" + CLOSED_BANK + "/" + CLOSED_ACCOUNT, CLIENT), "$.status")).isEqualTo("CLOSED");
    }

    @Test
    void nameEnquiryForAnUnknownOrMalformedAccount() throws Exception {
        HttpResponse<String> unknown = get("/accounts/" + BANK + "/9999999999999", CLIENT);
        assertThat(unknown.statusCode()).isEqualTo(404);
        assertThat((String) json(unknown, "$.code")).isEqualTo("ACCOUNT_NOT_FOUND");
        assertThat(get("/accounts/999999/" + ACCOUNT, CLIENT).statusCode()).isEqualTo(404);

        HttpResponse<String> malformed = get("/accounts/30A302/12", CLIENT);
        assertThat(malformed.statusCode()).isEqualTo(400);
        assertThat((String) json(malformed, "$.code")).isEqualTo("VALIDATION_FAILED");
    }

    @Test
    void aTransferIsAcceptedThenSettles() throws Exception {
        String reference = newReference();

        HttpResponse<String> accepted = post("/transfers", CLIENT, transfer(reference, BANK, ACCOUNT, "250.00"));

        assertThat(accepted.statusCode()).isEqualTo(202);
        assertThat(accepted.headers().firstValue("Location")).hasValue("/transfers/" + reference);
        assertThat((String) json(accepted, "$.status")).isEqualTo("PROCESSING");
        HttpResponse<String> settled = awaitStatus(reference, "SETTLED");
        assertThat((String) json(settled, "$.sessionId")).isEqualTo(json(accepted, "$.sessionId"));
        assertThat((String) json(settled, "$.settledAt")).isNotNull();
    }

    @Test
    void aRepeatedReferenceGetsTheFirstTransfer() throws Exception {
        String reference = newReference();
        HttpResponse<String> first = post("/transfers", CLIENT, transfer(reference, BANK, ACCOUNT, "40.00"));

        HttpResponse<String> again = post("/transfers", CLIENT, transfer(reference, BANK, ACCOUNT, "40"));
        HttpResponse<String> different = post("/transfers", CLIENT, transfer(reference, BANK, ACCOUNT, "41"));

        assertThat(again.statusCode()).isEqualTo(200);
        assertThat((String) json(again, "$.sessionId")).isEqualTo(json(first, "$.sessionId"));
        assertThat(different.statusCode()).isEqualTo(422);
        assertThat((String) json(different, "$.code")).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(rows(reference)).isEqualTo(1);
    }

    @Test
    void unknownAndClosedAccountsAreRefusedOutright() throws Exception {
        String toUnknown = newReference();
        String toClosed = newReference();

        HttpResponse<String> unknown = post("/transfers", CLIENT, transfer(toUnknown, BANK, "9999999999999", "10"));
        HttpResponse<String> closed = post("/transfers", CLIENT, transfer(toClosed, CLOSED_BANK, CLOSED_ACCOUNT, "10"));

        assertThat(unknown.statusCode()).isEqualTo(404);
        assertThat((String) json(unknown, "$.code")).isEqualTo("ACCOUNT_NOT_FOUND");
        assertThat(closed.statusCode()).isEqualTo(409);
        assertThat((String) json(closed, "$.code")).isEqualTo("ACCOUNT_NOT_ACTIVE");
        assertThat(rows(toUnknown) + rows(toClosed)).isZero();
    }

    @Test
    void parallelRequestsWithOneReferenceCreateOneTransfer() throws Exception {
        String reference = newReference();
        String body = transfer(reference, BANK, ACCOUNT, "500.00");
        List<Callable<HttpResponse<String>>> requests = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            requests.add(() -> post("/transfers", CLIENT, body));
        }

        List<HttpResponse<String>> responses = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(20)) {
            for (Future<HttpResponse<String>> response : pool.invokeAll(requests)) {
                responses.add(response.get());
            }
        }

        assertThat(responses).filteredOn(r -> r.statusCode() == 202).hasSize(1);
        assertThat(responses).filteredOn(r -> r.statusCode() == 200).hasSize(19);
        assertThat(rows(reference)).isEqualTo(1);
    }

    @Test
    void referencesBelongToOneClient() throws Exception {
        String reference = newReference();
        String other = TOKENS.service("another-client", "ghipss");

        assertThat(post("/transfers", CLIENT, transfer(reference, BANK, ACCOUNT, "5")).statusCode()).isEqualTo(202);
        assertThat(post("/transfers", other, transfer(reference, BANK, ACCOUNT, "5")).statusCode()).isEqualTo(202);

        assertThat(rows(reference)).isEqualTo(2);
        HttpResponse<String> stranger = get("/transfers/" + reference, TOKENS.service("third-client", "ghipss"));
        assertThat(stranger.statusCode()).isEqualTo(404);
        assertThat((String) json(stranger, "$.code")).isEqualTo("TRANSFER_NOT_FOUND");
    }

    @Test
    void invalidTransfersAreRefusedWithEveryProblem() throws Exception {
        HttpResponse<String> response = post("/transfers", CLIENT, """
                {"reference": "", "bankCode": "3003", "accountNumber": "12ab", "amount": -1, "currency": "GHC"}""");

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat((List<String>) json(response, "$.errors[*].field"))
                .containsExactlyInAnyOrder("reference", "bankCode", "accountNumber", "amount", "currency");
    }

    @Test
    void callsNeedATokenWithTheGhipssScope() throws Exception {
        String body = transfer(newReference(), BANK, ACCOUNT, "1");

        assertThat(post("/transfers", null, body).statusCode()).isEqualTo(401);
        assertThat(post("/transfers", TOKENS.service("transfer-service", "momo"), body).statusCode()).isEqualTo(403);
        assertThat(get("/accounts/" + BANK + "/" + ACCOUNT, TOKENS.customer(UUID.randomUUID())).statusCode()).isEqualTo(403);
    }

    /** Keeps docs/api/ghipss-simulator.yaml in step with the code; CI fails if it is not committed. */
    @Test
    void exportOpenApiSpec() throws Exception {
        HttpResponse<String> spec = get("/v3/api-docs.yaml", null);
        assertThat(spec.statusCode()).isEqualTo(200);
        String yaml = spec.body().replaceAll("(?m)^servers:\\n(?:[ -].*\\n)*", "");
        assertThat(yaml).contains("/transfers/{reference}", "/accounts/{bankCode}/{accountNumber}", "bearerToken");
        Path target = Path.of("../../docs/api/ghipss-simulator.yaml");
        Files.createDirectories(target.getParent());
        Files.writeString(target, yaml, StandardCharsets.UTF_8);
    }

    private HttpResponse<String> awaitStatus(String reference, String status) {
        return await().atMost(Duration.ofSeconds(10)).until(() -> get("/transfers/" + reference, CLIENT),
                response -> status.equals(json(response, "$.status")));
    }

    private int rows(String reference) {
        return jdbc.sql("SELECT count(*) FROM bank_transfer WHERE reference = ?").param(reference).query(Integer.class).single();
    }
}
