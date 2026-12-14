package gh.paylink.transfer.rail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import gh.paylink.transfer.Containers;
import gh.paylink.transfer.GhipssRail;
import gh.paylink.transfer.IntegrationTest;
import gh.paylink.transfer.rail.ghipss.BankStatusJob;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * #59: one round of the GhIPSS status job checks every SENT bank transfer, page after page, and leaves the
 * ones flagged for an admin alone, even when they are the oldest. The job is only run by the test here.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "paylink.rails.ghipss.poll-interval=1h",
        "paylink.rails.ghipss.status-batch-size=2"})
class BankStatusJobIT extends IntegrationTest {

    @DynamicPropertySource
    static void ghipss(DynamicPropertyRegistry registry) {
        registry.add("paylink.rails.ghipss.url", GhipssRail::url);
    }

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private BankStatusJob statusJob;

    private final UUID amaLogin = UUID.randomUUID();

    @Test
    void aRoundChecksEveryPageAndSkipsFlaggedTransfers() throws Exception {
        UUID wallet = accounts.newWallet(amaLogin, "1000.00");
        List<String> flagged = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            flagged.add(send(wallet));
        }
        // The oldest two: with the old query (oldest 50, flagged or not, no paging) they filled the batch.
        jdbc.sql("UPDATE transfer SET flagged_at = now(), flag_reason = 'NO_RAIL_RESULT' WHERE id IN (:ids)")
                .param("ids", flagged.stream().map(UUID::fromString).toList()).update();
        List<String> waiting = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            waiting.add(send(wallet));
        }
        await().atMost(Duration.ofSeconds(20)).until(() -> settledOnRail(waiting) && settledOnRail(flagged));

        assertThat(statusJob.checkSentTransfers()).as("five transfers in pages of two, in one round")
                .isGreaterThanOrEqualTo(5);

        assertThat(statuses(waiting)).containsOnly("COMPLETED");
        assertThat(statuses(flagged)).as("left for an admin, though GhIPSS settled them").containsOnly("SENT");
    }

    private String send(UUID wallet) throws Exception {
        String body = mvc.post().uri("/transfers")
                .header("Authorization", "Bearer " + TOKENS.customer(amaLogin))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"type": "BANK", "sourceAccountId": "%s", "destinationBankCode": "300302",
                         "destinationAccountNumber": "2020000000014", "amount": 10.00}""".formatted(wallet))
                .exchange().getResponse().getContentAsString();
        String id = com.jayway.jsonpath.JsonPath.read(body, "$.id");
        assertThat(statuses(List.of(id))).containsOnly("SENT");
        return id;
    }

    private List<String> statuses(List<String> ids) {
        return jdbc.sql("SELECT status FROM transfer WHERE id IN (:ids)")
                .param("ids", ids.stream().map(UUID::fromString).toList())
                .query(String.class).list();
    }

    private static boolean settledOnRail(List<String> references) throws SQLException {
        String url = Containers.POSTGRES.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/ghipss_db$1");
        try (Connection rail = DriverManager.getConnection(url, Containers.POSTGRES.getUsername(),
                Containers.POSTGRES.getPassword());
             var statement = rail.prepareStatement(
                     "SELECT count(*) FROM bank_transfer WHERE status = 'SETTLED' AND reference = ANY (?)")) {
            statement.setArray(1, rail.createArrayOf("varchar", references.toArray()));
            try (var result = statement.executeQuery()) {
                result.next();
                return result.getInt(1) == references.size();
            }
        }
    }

}
