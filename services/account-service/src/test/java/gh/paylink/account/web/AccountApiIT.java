package gh.paylink.account.web;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.account.IntegrationTest;
import gh.paylink.account.domain.Account;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@AutoConfigureMockMvc
class AccountApiIT extends IntegrationTest {

    @Autowired
    private MockMvcTester mvc;

    @Test
    void openAWalletThenReadItBack() {
        String phone = randomGhanaPhone();
        MvcTestResult created = post("/accounts", """
                {"fullName": "Ama Mensah", "phoneNumber": "%s"}""".formatted(phone));

        assertThat(created).hasStatus(201).bodyJson()
                .hasPathSatisfying("$.type", v -> v.assertThat().isEqualTo("WALLET"))
                .hasPathSatisfying("$.currency", v -> v.assertThat().isEqualTo("GHS"))
                .hasPathSatisfying("$.customer.phoneNumber", v -> v.assertThat().isEqualTo(phone));
        String id = created.getResponse().getHeader("Location").replace("/accounts/", "");

        assertThat(mvc.get().uri("/accounts/{id}", id)).hasStatusOk().bodyJson()
                .hasPathSatisfying("$.customer.fullName", v -> v.assertThat().isEqualTo("Ama Mensah"));
        assertThat(mvc.get().uri("/accounts/{id}/balance", id)).hasStatusOk().bodyJson()
                .hasPathSatisfying("$.availableBalance", v -> v.assertThat().asNumber().isEqualTo(0.0));
    }

    @Test
    void duplicatePhoneNumberIsAConflict() {
        String phone = randomGhanaPhone();
        String body = """
                {"fullName": "Kofi Boateng", "phoneNumber": "%s"}""".formatted(phone);
        assertThat(post("/accounts", body)).hasStatus(201);

        assertThat(post("/accounts", body)).hasStatus(409).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("CUSTOMER_ALREADY_EXISTS"));
    }

    @Test
    void invalidSignUpListsEveryBadField() {
        assertThat(post("/accounts", """
                {"fullName": "", "phoneNumber": "0241234567"}"""))
                .hasStatus(400).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("VALIDATION_FAILED"))
                .hasPathSatisfying("$.errors.length()", v -> v.assertThat().asNumber().isEqualTo(2));
    }

    @Test
    void unknownAccountIsNotFound() {
        assertThat(mvc.get().uri("/accounts/{id}", UUID.randomUUID())).hasStatus(404).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("ACCOUNT_NOT_FOUND"));
    }

    @Test
    void postingMovesMoneyAndShowsInHistoryNewestFirst() {
        UUID ama = newWallet("100.00");
        UUID kofi = newWallet();
        UUID transferId = UUID.randomUUID();
        String posting = """
                {"transferId": "%s", "debitAccountId": "%s", "creditAccountId": "%s", "amount": 60.00}"""
                .formatted(transferId, ama, kofi);

        assertThat(post("/internal/postings", posting)).hasStatus(201).bodyJson()
                .hasPathSatisfying("$.replayed", v -> v.assertThat().isEqualTo(false));
        assertThat(post("/internal/postings", posting)).hasStatus(200).bodyJson()
                .hasPathSatisfying("$.replayed", v -> v.assertThat().isEqualTo(true));

        assertThat(mvc.get().uri("/accounts/{id}/entries?size=1", ama)).hasStatusOk().bodyJson()
                .hasPathSatisfying("$.totalElements", v -> v.assertThat().asNumber().isEqualTo(2))
                .hasPathSatisfying("$.totalPages", v -> v.assertThat().asNumber().isEqualTo(2))
                .hasPathSatisfying("$.content[0].direction", v -> v.assertThat().isEqualTo("DEBIT"))
                .hasPathSatisfying("$.content[0].balanceAfter", v -> v.assertThat().asNumber().isEqualTo(40.0));
    }

    @Test
    void overdraftIsInsufficientFunds() {
        UUID ama = newWallet("5.00");
        assertThat(post("/internal/postings", """
                {"transferId": "%s", "debitAccountId": "%s", "creditAccountId": "%s", "amount": 5.01}"""
                .formatted(UUID.randomUUID(), ama, Account.FUNDING_ACCOUNT_ID)))
                .hasStatus(422).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("INSUFFICIENT_FUNDS"));
    }

    @Test
    void postingValidatesAmountAndAccounts() {
        UUID ama = newWallet();
        assertThat(post("/internal/postings", """
                {"transferId": "%s", "debitAccountId": "%s", "creditAccountId": "%s", "amount": 1.001}"""
                .formatted(UUID.randomUUID(), ama, ama)))
                .hasStatus(400).bodyJson()
                .hasPathSatisfying("$.errors[*].field", v -> v.assertThat().asArray()
                        .containsExactlyInAnyOrder("amount", "differentAccounts"));
    }

    @Test
    void pageSizeIsCapped() {
        assertThat(mvc.get().uri("/accounts/{id}/entries?size=500", newWallet())).hasStatus(400).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("VALIDATION_FAILED"));
    }

    /** Keeps docs/api/account-service.yaml in step with the code; CI fails if it is not committed. */
    @Test
    void exportOpenApiSpec() throws Exception {
        MvcTestResult spec = mvc.get().uri("/v3/api-docs.yaml").exchange();
        assertThat(spec).hasStatusOk();
        String yaml = spec.getResponse().getContentAsString(StandardCharsets.UTF_8)
                // The test server's URL is not part of the contract.
                .replaceAll("(?m)^servers:\\n(?:[ -].*\\n)*", "");
        assertThat(yaml).contains("/internal/postings", "/accounts/{id}/entries");
        Path target = Path.of("../../docs/api/account-service.yaml");
        Files.createDirectories(target.getParent());
        Files.writeString(target, yaml, StandardCharsets.UTF_8);
    }

    private MvcTestResult post(String uri, String json) {
        return mvc.post().uri(uri).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }
}
