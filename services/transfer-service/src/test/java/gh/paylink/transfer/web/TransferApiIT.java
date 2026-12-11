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

@AutoConfigureMockMvc
class TransferApiIT extends IntegrationTest {

    @Autowired
    private MockMvcTester mvc;

    /** The Phase 1 task: create two wallets, transfer, assert both balances. */
    @Test
    void walletTransferCompletesAndMovesBothBalances() {
        UUID ama = accounts.newWallet("200.00");
        UUID kofi = accounts.newWallet();

        MvcTestResult result = transfer(ama, kofi, "75.50");

        assertThat(result).hasStatus(201).bodyJson()
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("COMPLETED"))
                .hasPathSatisfying("$.type", v -> v.assertThat().isEqualTo("WALLET"))
                .hasPathSatisfying("$.narration", v -> v.assertThat().isEqualTo("Test transfer"));
        assertThat(accounts.balance(ama)).isEqualByComparingTo("124.50");
        assertThat(accounts.balance(kofi)).isEqualByComparingTo("75.50");

        String location = result.getResponse().getHeader("Location");
        assertThat(mvc.get().uri(location)).hasStatusOk().bodyJson()
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("COMPLETED"));
    }

    @Test
    void insufficientFundsFailsTheTransferAndMovesNothing() {
        UUID ama = accounts.newWallet("20.00");
        UUID kofi = accounts.newWallet();

        MvcTestResult result = transfer(ama, kofi, "20.01");

        assertThat(result).hasStatus(422).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("INSUFFICIENT_FUNDS"))
                .hasPathSatisfying("$.transferId", v -> v.assertThat().isNotNull());
        assertThat(mvc.get().uri(result.getResponse().getHeader("Location"))).hasStatusOk().bodyJson()
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("FAILED"))
                .hasPathSatisfying("$.failureReason", v -> v.assertThat().isEqualTo("INSUFFICIENT_FUNDS"));
        assertThat(accounts.balance(ama)).isEqualByComparingTo("20.00");
        assertThat(accounts.balance(kofi)).isEqualByComparingTo("0.00");
    }

    @Test
    void unknownDestinationFailsAsAccountNotFound() {
        UUID ama = accounts.newWallet("20.00");

        assertThat(transfer(ama, UUID.randomUUID(), "5.00")).hasStatus(404).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("ACCOUNT_NOT_FOUND"));
        assertThat(accounts.balance(ama)).isEqualByComparingTo("20.00");
    }

    @Test
    void invalidRequestIsRejectedBeforeAnythingIsStored() {
        UUID ama = UUID.randomUUID();
        assertThat(post("""
                {"sourceAccountId": "%s", "destinationAccountId": "%s", "amount": 0}""".formatted(ama, ama)))
                .hasStatus(400).bodyJson()
                .hasPathSatisfying("$.errors[*].field", v -> v.assertThat().asArray()
                        .containsExactlyInAnyOrder("amount", "differentAccounts"));
    }

    @Test
    void unknownTransferIsNotFound() {
        assertThat(mvc.get().uri("/transfers/{id}", UUID.randomUUID())).hasStatus(404).bodyJson()
                .hasPathSatisfying("$.code", v -> v.assertThat().isEqualTo("TRANSFER_NOT_FOUND"));
    }

    @Test
    void listingShowsTransfersInAndOutNewestFirst() {
        UUID ama = accounts.newWallet("100.00");
        UUID kofi = accounts.newWallet("100.00");
        transfer(ama, kofi, "10.00");
        transfer(kofi, ama, "3.00");

        assertThat(mvc.get().uri("/transfers?accountId={id}", ama)).hasStatusOk().bodyJson()
                .hasPathSatisfying("$.totalElements", v -> v.assertThat().asNumber().isEqualTo(2))
                .hasPathSatisfying("$.content[0].amount", v -> v.assertThat().asNumber().isEqualTo(3.0))
                .hasPathSatisfying("$.content[1].amount", v -> v.assertThat().asNumber().isEqualTo(10.0));
    }

    /** Keeps docs/api/transfer-service.yaml in step with the code; CI fails if it is not committed. */
    @Test
    void exportOpenApiSpec() throws Exception {
        MvcTestResult spec = mvc.get().uri("/v3/api-docs.yaml").exchange();
        assertThat(spec).hasStatusOk();
        String yaml = spec.getResponse().getContentAsString(StandardCharsets.UTF_8)
                .replaceAll("(?m)^servers:\\n(?:[ -].*\\n)*", "");
        assertThat(yaml).contains("/transfers/{id}");
        Files.writeString(Path.of("../../docs/api/transfer-service.yaml"), yaml, StandardCharsets.UTF_8);
    }

    private MvcTestResult transfer(UUID from, UUID to, String amount) {
        return post("""
                {"sourceAccountId": "%s", "destinationAccountId": "%s", "amount": %s, "narration": "Test transfer"}"""
                .formatted(from, to, amount));
    }

    private MvcTestResult post(String json) {
        return mvc.post().uri("/transfers").contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }
}
