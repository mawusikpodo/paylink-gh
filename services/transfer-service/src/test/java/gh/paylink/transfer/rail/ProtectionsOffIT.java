package gh.paylink.transfer.rail;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.transfer.GhipssRail;
import gh.paylink.transfer.IntegrationTest;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** #55: the measurement switch. With protections off, rails are tried once and keys are ignored. */
@AutoConfigureMockMvc
@TestPropertySource(properties = "paylink.transfers.protections.enabled=false")
class ProtectionsOffIT extends IntegrationTest {

    @DynamicPropertySource
    static void rails(DynamicPropertyRegistry registry) {
        registry.add("paylink.rails.ghipss.url", GhipssRail::url);
    }

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private RailGuards guards;

    private final UUID amaLogin = UUID.randomUUID();
    private final String ama = TOKENS.customer(amaLogin);

    @AfterEach
    void noFaults() {
        GhipssRail.noFaults();
        guards.get("ghipss").breaker().reset();
    }

    @Test
    void theSameKeyTwiceMovesMoneyTwice() {
        UUID wallet = accounts.newWallet(amaLogin, "100.00");
        UUID kofi = accounts.newWallet();
        UUID key = UUID.randomUUID();
        String body = """
                {"sourceAccountId": "%s", "destinationAccountId": "%s", "amount": 10}""".formatted(wallet, kofi);

        assertThat(post(body, key)).hasStatus(201).doesNotContainHeader("Idempotent-Replayed");
        assertThat(post(body, key)).hasStatus(201).doesNotContainHeader("Idempotent-Replayed");
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("80.00");
    }

    @Test
    void aFailingRailIsTriedOnce() {
        GhipssRail.faults("{\"failureRate\": 1}");
        CircuitBreaker breaker = guards.get("ghipss").breaker();
        breaker.reset();
        UUID wallet = accounts.newWallet(amaLogin, "100.00");

        assertThat(post("""
                {"type": "BANK", "sourceAccountId": "%s", "destinationBankCode": "300302",
                 "destinationAccountNumber": "2020000000014", "amount": 10}""".formatted(wallet), null))
                .hasStatus(202).bodyJson().hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("DEBITED"));
        // Exact call counts are disturbed by this context's jobs on the shared rail; RailGuardTest pins
        // that one try is made. Here: the switch reaches the guards.
        assertThat(breaker.getMetrics().getNumberOfFailedCalls()).isGreaterThanOrEqualTo(1);
        assertThat(guards.get("ghipss").maxAttempts()).isEqualTo(1);
        assertThat(guards.get("momo").maxAttempts()).isEqualTo(1);
    }

    private MvcTestResult post(String body, UUID key) {
        var request = mvc.post().uri("/transfers").header("Authorization", "Bearer " + ama)
                .contentType(MediaType.APPLICATION_JSON).content(body);
        if (key != null) {
            request = request.header("Idempotency-Key", key.toString());
        }
        return request.exchange();
    }
}
