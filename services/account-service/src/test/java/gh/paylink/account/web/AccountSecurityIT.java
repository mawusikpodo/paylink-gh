package gh.paylink.account.web;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.account.IntegrationTest;
import gh.paylink.common.security.TestTokens;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** #22: 401 and 403 for every endpoint, with real signed tokens. */
@AutoConfigureMockMvc
class AccountSecurityIT extends IntegrationTest {

    @Autowired
    private MockMvcTester mvc;

    private UUID owner;
    private UUID wallet;

    @BeforeEach
    void wallet() {
        owner = UUID.randomUUID();
        wallet = newWallet(owner);
    }

    static Stream<String> everyEndpoint() {
        return Stream.of("POST /accounts", "GET /accounts/{id}", "GET /accounts/{id}/holder", "GET /accounts/{id}/balance",
                "GET /accounts/{id}/entries", "POST /internal/postings", "GET /internal/accounts/{id}/contact");
    }

    @ParameterizedTest(name = "{0} without a token is 401")
    @MethodSource("everyEndpoint")
    void noTokenIs401(String endpoint) {
        MvcTestResult result = call(endpoint, null);

        assertThat(result).hasStatus(401)
                .bodyJson().hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("UNAUTHENTICATED"));
        // RFC 6750 challenge; Spring Security 7 adds an RFC 9728 resource_metadata hint after it.
        assertThat(result.getResponse().getHeader("WWW-Authenticate")).startsWith("Bearer");
    }

    @ParameterizedTest(name = "{0} with a bad token is 401")
    @MethodSource("everyEndpoint")
    void badTokensAre401(String endpoint) {
        TestTokens otherServer = TestTokens.generate();
        TestTokens otherIssuer = TestTokens.generate("http://someone-else.test");
        for (String token : List.of("not-a-jwt", TOKENS.expiredCustomer(owner), otherServer.customer(owner),
                otherIssuer.customer(owner))) {
            assertThat(call(endpoint, token)).as(endpoint).hasStatus(401).bodyJson()
                    .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("UNAUTHENTICATED"));
        }
    }

    @Test
    void onlyOnboardingOrAnAdminOpensWallets() {
        assertThat(call("POST /accounts", TOKENS.customer(owner))).hasStatus(403).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("FORBIDDEN"));
        assertThat(call("POST /accounts", TOKENS.service("transfer-service", "internal.postings"))).hasStatus(403);
        assertThat(call("POST /accounts", TOKENS.service("onboarding-service", "accounts.write"))).hasStatus(201);
        assertThat(call("POST /accounts", TOKENS.admin(UUID.randomUUID()))).hasStatus(201);
    }

    @ParameterizedTest(name = "{0}: owner and admin yes, anyone else 403")
    @MethodSource("readEndpoints")
    void customersReadOnlyTheirOwnAccounts(String endpoint) {
        assertThat(call(endpoint, TOKENS.customer(owner))).hasStatus(200);
        assertThat(call(endpoint, TOKENS.admin(UUID.randomUUID()))).hasStatus(200);
        assertThat(call(endpoint, TOKENS.customer(UUID.randomUUID()))).as("another customer").hasStatus(403)
                .bodyJson().hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("FORBIDDEN"));
        assertThat(call(endpoint, TOKENS.service("transfer-service", "internal.postings"))).as("a service")
                .hasStatus(403);
        assertThat(call(endpoint, TOKENS.user(owner))).as("the owner's login without a role").hasStatus(403);
    }

    static Stream<String> readEndpoints() {
        return Stream.of("GET /accounts/{id}", "GET /accounts/{id}/balance", "GET /accounts/{id}/entries");
    }

    @Test
    void aCustomerCannotProbeForAccountsThatDoNotExist() {
        assertThat(mvc.get().uri("/accounts/{id}", UUID.randomUUID())
                .header("Authorization", "Bearer " + TOKENS.customer(owner)).exchange())
                .hasStatus(403);
    }

    @Test
    void systemAccountsAreForAdminsOnly() {
        String funding = "/accounts/00000000-0000-0000-0000-000000000001";
        assertThat(mvc.get().uri(funding).header("Authorization", "Bearer " + TOKENS.customer(owner)).exchange())
                .hasStatus(403);
        assertThat(mvc.get().uri(funding).header("Authorization", "Bearer " + TOKENS.admin(UUID.randomUUID())).exchange())
                .hasStatus(200);
    }

    /** #31: a name enquiry is open to partners with the lookup scope, customers and admins; nothing else. */
    @Test
    void nameEnquiryShowsOnlyAMaskedNameToPartnersCustomersAndAdmins() {
        String partner = TOKENS.user(UUID.randomUUID(), "PARTNER");
        String partnerWithScope = TOKENS.partner("demo-partner");
        for (String token : List.of(partnerWithScope, TOKENS.customer(UUID.randomUUID()), TOKENS.admin(UUID.randomUUID()))) {
            assertThat(call("GET /accounts/{id}/holder", token)).hasStatusOk().bodyJson()
                    .hasPathSatisfying("$.holderName", v -> v.assertThat().isEqualTo("Test C."))
                    .hasPathSatisfying("$.currency", v -> v.assertThat().isEqualTo("GHS"))
                    .doesNotHavePath("$.phoneNumber")
                    .doesNotHavePath("$.availableBalance");
        }
        assertThat(call("GET /accounts/{id}/holder", partner)).as("a partner role without the scope").hasStatus(403);
        assertThat(call("GET /accounts/{id}/holder", TOKENS.service("transfer-service", "internal.postings")))
                .as("a service without the scope").hasStatus(403);
    }

    @Test
    void nameEnquiryAnswersOnlyForCustomerWallets() {
        String partner = TOKENS.partner("demo-partner");
        assertThat(mvc.get().uri("/accounts/00000000-0000-0000-0000-000000000001/holder")
                .header("Authorization", "Bearer " + partner).exchange()).hasStatus(404);
        assertThat(mvc.get().uri("/accounts/" + UUID.randomUUID() + "/holder")
                .header("Authorization", "Bearer " + partner).exchange()).hasStatus(404).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("ACCOUNT_NOT_FOUND"));
    }

    @Test
    void partnersCannotReadAccountsBalancesOrHistory() {
        String partner = TOKENS.partner("demo-partner");
        for (String endpoint : List.of("GET /accounts/{id}", "GET /accounts/{id}/balance", "GET /accounts/{id}/entries")) {
            assertThat(call(endpoint, partner)).as(endpoint).hasStatus(403);
        }
    }

    @Test
    void postingsNeedTheServiceScope() {
        assertThat(call("POST /internal/postings", TOKENS.customer(owner))).as("a customer").hasStatus(403)
                .bodyJson().hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("FORBIDDEN"));
        assertThat(call("POST /internal/postings", TOKENS.admin(UUID.randomUUID()))).as("an admin").hasStatus(403);
        assertThat(call("POST /internal/postings", TOKENS.service("onboarding-service", "accounts.write")))
                .as("another scope").hasStatus(403);
        assertThat(call("POST /internal/postings", TOKENS.service("transfer-service", "internal.postings")))
                .hasStatus(201);
    }

    @Test
    void healthAndApiDocsStayOpen() {
        assertThat(mvc.get().uri("/actuator/health").exchange()).hasStatusOk();
        assertThat(mvc.get().uri("/v3/api-docs").exchange()).hasStatusOk();
    }

    @Test
    void onlyNotificationServiceReadsAWalletHoldersPhoneNumber() {
        String contact = "GET /internal/accounts/{id}/contact";

        assertThat(call(contact, TOKENS.service("notification-service", "accounts.contact"))).hasStatus(200).bodyJson()
                .hasPathSatisfying("$.accountId", v -> v.assertThat().isEqualTo(wallet.toString()))
                .hasPathSatisfying("$.phoneNumber", v -> v.assertThat().asString().matches("\\+233[0-9]{9}"));
        assertThat(call(contact, TOKENS.customer(owner))).as("the owner").hasStatus(403);
        assertThat(call(contact, TOKENS.admin(UUID.randomUUID()))).as("an admin").hasStatus(403);
        assertThat(call(contact, TOKENS.service("transfer-service", "internal.postings"))).hasStatus(403);
        assertThat(call(contact, TOKENS.service("demo-partner", "accounts.lookup"))).hasStatus(403);
    }

    @Test
    void systemAccountsAndUnknownIdsHaveNoContact() {
        String token = TOKENS.service("notification-service", "accounts.contact");
        for (String id : List.of("00000000-0000-0000-0000-000000000001", UUID.randomUUID().toString())) {
            assertThat(mvc.get().uri("/internal/accounts/" + id + "/contact").header("Authorization", "Bearer " + token)
                    .exchange()).hasStatus(404).bodyJson()
                    .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("ACCOUNT_NOT_FOUND"));
        }
    }

    private MvcTestResult call(String endpoint, String token) {
        String[] parts = endpoint.split(" ");
        String path = parts[1].replace("{id}", wallet.toString());
        var request = parts[0].equals("GET") ? mvc.get().uri(path) : mvc.post().uri(path);
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (parts[0].equals("POST")) {
            request.contentType(MediaType.APPLICATION_JSON).content(body(parts[1]));
        }
        return request.exchange();
    }

    private String body(String path) {
        if (path.equals("/accounts")) {
            return """
                    {"fullName": "Esi Badu", "phoneNumber": "%s", "authUserId": "%s"}"""
                    .formatted(randomGhanaPhone(), UUID.randomUUID());
        }
        UUID funded = newWallet("10.00");
        return """
                {"transferId": "%s", "debitAccountId": "%s", "creditAccountId": "%s", "amount": 1.00}"""
                .formatted(UUID.randomUUID(), funded, wallet);
    }
}
