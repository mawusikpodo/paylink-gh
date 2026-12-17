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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** The account API over HTTP with real Postgres, each call carrying the token its caller would hold. */
@AutoConfigureMockMvc
class AccountApiIT extends IntegrationTest {

    private final String onboarding = TOKENS.service("onboarding-service", "accounts.write");
    private final String transferService = TOKENS.service("transfer-service", "internal.postings");
    private final String admin = TOKENS.admin(UUID.randomUUID());

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private JdbcClient audit;

    @Test
    void onboardingOpensAWalletAndItsOwnerReadsItBack() {
        String phone = randomGhanaPhone();
        UUID login = UUID.randomUUID();
        MvcTestResult created = post("/accounts", onboarding, """
                {"fullName": "Ama Mensah", "phoneNumber": "%s", "authUserId": "%s"}""".formatted(phone, login));

        assertThat(created).hasStatus(201).bodyJson()
                .hasPathSatisfying("$.type", v -> v.assertThat().isEqualTo("WALLET"))
                .hasPathSatisfying("$.currency", v -> v.assertThat().isEqualTo("GHS"))
                .hasPathSatisfying("$.customer.phoneNumber", v -> v.assertThat().isEqualTo(phone));
        String id = created.getResponse().getHeader("Location").replace("/accounts/", "");

        String owner = TOKENS.customer(login);
        assertThat(get("/accounts/" + id, owner)).hasStatusOk().bodyJson()
                .hasPathSatisfying("$.customer.fullName", v -> v.assertThat().isEqualTo("Ama Mensah"));
        assertThat(get("/accounts/" + id + "/balance", owner)).hasStatusOk().bodyJson()
                .hasPathSatisfying("$.availableBalance", v -> v.assertThat().asNumber().isEqualTo(0.0));
    }

    /** #131: opening an account is audited with who asked; a refused one is recorded against the login. */
    @Test
    void openingAnAccountIsAudited() {
        UUID adminId = UUID.randomUUID();
        UUID login = UUID.randomUUID();
        String phone = randomGhanaPhone();
        MvcTestResult byAdmin = post("/accounts", TOKENS.admin(adminId), """
                {"fullName": "Esi Ansah", "phoneNumber": "%s", "authUserId": "%s"}""".formatted(phone, login));
        assertThat(byAdmin).hasStatus(201);
        String account = byAdmin.getResponse().getHeader("Location").replace("/accounts/", "");

        assertThat(audit.sql("SELECT actor || ' ' || action || ' ' || outcome FROM audit_log WHERE target = ?")
                .param(account).query(String.class).list()).containsExactly(adminId + " ACCOUNT_OPEN SUCCEEDED");

        assertThat(post("/accounts", onboarding, """
                {"fullName": "Esi Again", "phoneNumber": "%s", "authUserId": "%s"}""".formatted(phone, login)))
                .hasStatus(409);
        assertThat(audit.sql("SELECT actor || ' ' || outcome || ' ' || detail FROM audit_log WHERE target = ?")
                .param("login " + login).query(String.class).list())
                .containsExactly("onboarding-service FAILED CUSTOMER_ALREADY_EXISTS: A customer with this phone number already exists");
    }

    @Test
    void duplicatePhoneNumberOrLoginIsAConflict() {
        String phone = randomGhanaPhone();
        UUID login = UUID.randomUUID();
        assertThat(post("/accounts", onboarding, """
                {"fullName": "Kofi Boateng", "phoneNumber": "%s", "authUserId": "%s"}""".formatted(phone, login)))
                .hasStatus(201);

        assertThat(post("/accounts", onboarding, """
                {"fullName": "Kofi Boateng", "phoneNumber": "%s", "authUserId": "%s"}""".formatted(phone, UUID.randomUUID())))
                .hasStatus(409).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("CUSTOMER_ALREADY_EXISTS"));
        assertThat(post("/accounts", onboarding, """
                {"fullName": "Kofi Again", "phoneNumber": "%s", "authUserId": "%s"}""".formatted(randomGhanaPhone(), login)))
                .hasStatus(409);
    }

    @Test
    void invalidSignUpListsEveryBadField() {
        assertThat(post("/accounts", onboarding, """
                {"fullName": "", "phoneNumber": "0241234567"}"""))
                .hasStatus(400).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("VALIDATION_FAILED"))
                .hasPathSatisfying("$.errors[*].field", v -> v.assertThat().asArray()
                        .containsExactlyInAnyOrder("authUserId", "fullName", "phoneNumber"));
    }

    @Test
    void unknownAccountIsNotFoundForAnAdmin() {
        assertThat(get("/accounts/" + UUID.randomUUID(), admin)).hasStatus(404).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("ACCOUNT_NOT_FOUND"));
    }

    @Test
    void postingMovesMoneyAndShowsInHistoryNewestFirst() {
        UUID amaLogin = UUID.randomUUID();
        UUID ama = newWallet(amaLogin);
        fund(ama, "100.00");
        UUID kofi = newWallet();
        String posting = """
                {"transferId": "%s", "debitAccountId": "%s", "creditAccountId": "%s", "amount": 60.00}"""
                .formatted(UUID.randomUUID(), ama, kofi);

        assertThat(post("/internal/postings", transferService, posting)).hasStatus(201).bodyJson()
                .hasPathSatisfying("$.replayed", v -> v.assertThat().isEqualTo(false));
        assertThat(post("/internal/postings", transferService, posting)).hasStatus(200).bodyJson()
                .hasPathSatisfying("$.replayed", v -> v.assertThat().isEqualTo(true));

        assertThat(get("/accounts/" + ama + "/entries?size=1", TOKENS.customer(amaLogin))).hasStatusOk().bodyJson()
                .hasPathSatisfying("$.totalElements", v -> v.assertThat().asNumber().isEqualTo(2))
                .hasPathSatisfying("$.totalPages", v -> v.assertThat().asNumber().isEqualTo(2))
                .hasPathSatisfying("$.content[0].direction", v -> v.assertThat().isEqualTo("DEBIT"))
                .hasPathSatisfying("$.content[0].balanceAfter", v -> v.assertThat().asNumber().isEqualTo(40.0));
    }

    @Test
    void overdraftIsInsufficientFunds() {
        UUID ama = newWallet("5.00");
        assertThat(post("/internal/postings", transferService, """
                {"transferId": "%s", "debitAccountId": "%s", "creditAccountId": "%s", "amount": 5.01}"""
                .formatted(UUID.randomUUID(), ama, Account.FUNDING_ACCOUNT_ID)))
                .hasStatus(422).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("INSUFFICIENT_FUNDS"));
    }

    @Test
    void postingValidatesAmountAndAccounts() {
        UUID ama = newWallet();
        assertThat(post("/internal/postings", transferService, """
                {"transferId": "%s", "debitAccountId": "%s", "creditAccountId": "%s", "amount": 1.001}"""
                .formatted(UUID.randomUUID(), ama, ama)))
                .hasStatus(400).bodyJson()
                .hasPathSatisfying("$.errors[*].field", v -> v.assertThat().asArray()
                        .containsExactlyInAnyOrder("amount", "differentAccounts"));
    }

    @Test
    void pageSizeIsCapped() {
        assertThat(get("/accounts/" + newWallet() + "/entries?size=500", admin)).hasStatus(400).bodyJson()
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
        assertThat(yaml).contains("/internal/postings", "/accounts/{id}/entries", "bearerToken", "authUserId");
        Path target = Path.of("../../docs/api/account-service.yaml");
        Files.createDirectories(target.getParent());
        Files.writeString(target, yaml, StandardCharsets.UTF_8);
    }

    private MvcTestResult get(String uri, String token) {
        return mvc.get().uri(uri).header("Authorization", "Bearer " + token).exchange();
    }

    private MvcTestResult post(String uri, String token, String json) {
        return mvc.post().uri(uri).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }
}
