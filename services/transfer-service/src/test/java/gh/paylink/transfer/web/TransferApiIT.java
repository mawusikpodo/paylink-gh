package gh.paylink.transfer.web;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.transfer.IntegrationTest;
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

/** Transfers over HTTP as a signed-in customer, against real auth-service and account-service. */
@AutoConfigureMockMvc
class TransferApiIT extends IntegrationTest {

    @Autowired
    private MockMvcTester mvc;

    private final UUID amaLogin = UUID.randomUUID();
    private final String ama = TOKENS.customer(amaLogin);

    /** The Phase 1 task: create two wallets, transfer, assert both balances. */
    @Test
    void walletTransferCompletesAndMovesBothBalances() {
        UUID amaWallet = accounts.newWallet(amaLogin, "200.00");
        UUID kofi = accounts.newWallet();

        MvcTestResult result = transfer(ama, amaWallet, kofi, "75.50");

        assertThat(result).hasStatus(201).bodyJson()
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("COMPLETED"))
                .hasPathSatisfying("$.type", v -> v.assertThat().isEqualTo("WALLET"))
                .hasPathSatisfying("$.narration", v -> v.assertThat().isEqualTo("Test transfer"));
        assertThat(accounts.balance(amaWallet)).isEqualByComparingTo("124.50");
        assertThat(accounts.balance(kofi)).isEqualByComparingTo("75.50");

        String location = result.getResponse().getHeader("Location");
        assertThat(get(location, ama)).hasStatusOk().bodyJson()
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("COMPLETED"));
    }

    @Test
    void insufficientFundsFailsTheTransferAndMovesNothing() {
        UUID amaWallet = accounts.newWallet(amaLogin, "20.00");
        UUID kofi = accounts.newWallet();

        MvcTestResult result = transfer(ama, amaWallet, kofi, "20.01");

        assertThat(result).hasStatus(422).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("INSUFFICIENT_FUNDS"))
                .hasPathSatisfying("$.transferId", v -> v.assertThat().isNotNull());
        assertThat(get(result.getResponse().getHeader("Location"), ama)).hasStatusOk().bodyJson()
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("FAILED"))
                .hasPathSatisfying("$.failureReason", v -> v.assertThat().isEqualTo("INSUFFICIENT_FUNDS"));
        assertThat(accounts.balance(amaWallet)).isEqualByComparingTo("20.00");
        assertThat(accounts.balance(kofi)).isEqualByComparingTo("0.00");
    }

    @Test
    void unknownDestinationFailsAsAccountNotFound() {
        UUID amaWallet = accounts.newWallet(amaLogin, "20.00");

        assertThat(transfer(ama, amaWallet, UUID.randomUUID(), "5.00")).hasStatus(404).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("ACCOUNT_NOT_FOUND"));
        assertThat(accounts.balance(amaWallet)).isEqualByComparingTo("20.00");
    }

    @Test
    void invalidRequestIsRejectedBeforeAnythingIsStored() {
        UUID wallet = UUID.randomUUID();
        assertThat(post(ama, """
                {"sourceAccountId": "%s", "destinationAccountId": "%s", "amount": 0}""".formatted(wallet, wallet)))
                .hasStatus(400).bodyJson()
                .hasPathSatisfying("$.errors[*].field", v -> v.assertThat().asArray()
                        .containsExactlyInAnyOrder("amount", "differentAccounts"));
    }

    @Test
    void unknownTransferIsNotFound() {
        assertThat(get("/transfers/" + UUID.randomUUID(), ama)).hasStatus(404).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("TRANSFER_NOT_FOUND"));
    }

    @Test
    void listingShowsTransfersInAndOutNewestFirst() {
        UUID kofiLogin = UUID.randomUUID();
        UUID amaWallet = accounts.newWallet(amaLogin, "100.00");
        UUID kofiWallet = accounts.newWallet(kofiLogin, "100.00");
        transfer(ama, amaWallet, kofiWallet, "10.00");
        transfer(TOKENS.customer(kofiLogin), kofiWallet, amaWallet, "3.00");

        assertThat(get("/transfers?accountId=" + amaWallet, ama)).hasStatusOk().bodyJson()
                .hasPathSatisfying("$.totalElements", v -> v.assertThat().asNumber().isEqualTo(2))
                .hasPathSatisfying("$.content[0].amount", v -> v.assertThat().asNumber().isEqualTo(3.0))
                .hasPathSatisfying("$.content[1].amount", v -> v.assertThat().asNumber().isEqualTo(10.0));
    }

    // #23: who may send and who may read.

    @Test
    void everyEndpointNeedsAToken() {
        for (MvcTestResult result : new MvcTestResult[] {
                mvc.post().uri("/transfers").contentType(MediaType.APPLICATION_JSON).content("{}").exchange(),
                mvc.get().uri("/transfers/{id}", UUID.randomUUID()).exchange(),
                mvc.get().uri("/transfers?accountId={id}", UUID.randomUUID()).exchange()}) {
            assertThat(result).hasStatus(401).bodyJson()
                    .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("UNAUTHENTICATED"));
        }
        assertThat(transfer(TOKENS.expiredCustomer(amaLogin), UUID.randomUUID(), UUID.randomUUID(), "1.00"))
                .hasStatus(401);
    }

    @Test
    void nobodySendsFromSomeoneElsesWalletAndNothingIsStored() {
        UUID amaWallet = accounts.newWallet(amaLogin, "50.00");
        String mallory = TOKENS.customer(UUID.randomUUID());

        assertThat(transfer(mallory, amaWallet, accounts.newWallet(), "10.00")).hasStatus(403).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("FORBIDDEN"));
        assertThat(transfer(mallory, UUID.randomUUID(), accounts.newWallet(), "10.00"))
                .as("an account that does not exist looks the same").hasStatus(403);

        assertThat(accounts.balance(amaWallet)).isEqualByComparingTo("50.00");
        assertThat(get("/transfers?accountId=" + amaWallet, TOKENS.admin(UUID.randomUUID()))).hasStatusOk().bodyJson()
                .hasPathSatisfying("$.totalElements", v -> v.assertThat().asNumber().isEqualTo(0));
    }

    @Test
    void onlyCustomersSendMoney() {
        UUID amaWallet = accounts.newWallet(amaLogin, "50.00");
        UUID kofi = accounts.newWallet();

        assertThat(transfer(TOKENS.admin(UUID.randomUUID()), amaWallet, kofi, "1.00")).hasStatus(403);
        assertThat(transfer(TOKENS.service("transfer-service", "internal.postings"), amaWallet, kofi, "1.00"))
                .hasStatus(403);
        assertThat(accounts.balance(amaWallet)).isEqualByComparingTo("50.00");
    }

    @Test
    void senderRecipientAndAdminReadATransferAndNobodyElseCanTellItExists() {
        UUID kofiLogin = UUID.randomUUID();
        UUID amaWallet = accounts.newWallet(amaLogin, "50.00");
        UUID kofiWallet = accounts.newWallet(kofiLogin);
        String location = transfer(ama, amaWallet, kofiWallet, "5.00").getResponse().getHeader("Location");

        assertThat(get(location, ama)).as("sender").hasStatusOk();
        assertThat(get(location, TOKENS.customer(kofiLogin))).as("recipient").hasStatusOk();
        assertThat(get(location, TOKENS.admin(UUID.randomUUID()))).as("admin").hasStatusOk();
        assertThat(get(location, TOKENS.customer(UUID.randomUUID()))).as("anyone else").hasStatus(404).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("TRANSFER_NOT_FOUND"));
    }

    @Test
    void customersListOnlyTheirOwnAccounts() {
        UUID amaWallet = accounts.newWallet(amaLogin, "50.00");

        assertThat(get("/transfers?accountId=" + amaWallet, TOKENS.customer(UUID.randomUUID()))).hasStatus(403)
                .bodyJson().hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("FORBIDDEN"));
        assertThat(get("/transfers?accountId=" + amaWallet, ama)).hasStatusOk();
    }

    /** Keeps docs/api/transfer-service.yaml in step with the code; CI fails if it is not committed. */
    @Test
    void exportOpenApiSpec() throws Exception {
        MvcTestResult spec = mvc.get().uri("/v3/api-docs.yaml").exchange();
        assertThat(spec).hasStatusOk();
        String yaml = spec.getResponse().getContentAsString(StandardCharsets.UTF_8)
                .replaceAll("(?m)^servers:\\n(?:[ -].*\\n)*", "");
        assertThat(yaml).contains("/transfers/{id}", "bearerToken");
        Files.writeString(Path.of("../../docs/api/transfer-service.yaml"), yaml, StandardCharsets.UTF_8);
    }

    private MvcTestResult transfer(String token, UUID from, UUID to, String amount) {
        return post(token, """
                {"sourceAccountId": "%s", "destinationAccountId": "%s", "amount": %s, "narration": "Test transfer"}"""
                .formatted(from, to, amount));
    }

    private MvcTestResult post(String token, String json) {
        return mvc.post().uri("/transfers").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    private MvcTestResult get(String uri, String token) {
        return mvc.get().uri(uri).header("Authorization", "Bearer " + token).exchange();
    }
}
