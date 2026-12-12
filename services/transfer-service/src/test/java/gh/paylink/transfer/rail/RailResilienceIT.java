package gh.paylink.transfer.rail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jayway.jsonpath.JsonPath;
import gh.paylink.transfer.GhipssRail;
import gh.paylink.transfer.IntegrationTest;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * #55: retries, the circuit breaker and the dispatch job against the real ghipss-simulator, with its
 * fault settings. Shorter windows and waits than production, so the tests run in seconds.
 */
@AutoConfigureMockMvc
class RailResilienceIT extends IntegrationTest {

    private static final String BANK = "300302";
    private static final String ACCOUNT = "2020000000014";

    @DynamicPropertySource
    static void rails(DynamicPropertyRegistry registry) {
        registry.add("paylink.rails.ghipss.url", GhipssRail::url);
        registry.add("paylink.rails.ghipss.poll-interval", () -> "300ms");
        registry.add("paylink.resilience.dispatch-interval", () -> "300ms");
        registry.add("paylink.resilience.dispatch-after", () -> "500ms");
        registry.add("paylink.resilience.rails.ghipss.sliding-window", () -> "10");
        registry.add("paylink.resilience.rails.ghipss.open-duration", () -> "2s");
    }

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private RailGuards guards;

    @Autowired
    private MeterRegistry meters;

    private final UUID amaLogin = UUID.randomUUID();
    private final String ama = TOKENS.customer(amaLogin);
    private CircuitBreaker breaker;

    @BeforeEach
    void closedBreaker() {
        breaker = guards.get("ghipss").breaker();
        breaker.reset();
    }

    @AfterEach
    void noFaults() {
        GhipssRail.noFaults();
        breaker.reset();
    }

    @Test
    void aFailingSendIsTriedThreeTimesThenParkedAndSentWhenTheRailRecovers() {
        GhipssRail.faults("{\"failureRate\": 1}");
        UUID wallet = accounts.newWallet(amaLogin, "100.00");
        double givenUp = retries("failed_with_retry");

        MvcTestResult sent = bank(wallet, "25.00");

        assertThat(sent).hasStatus(202).bodyJson()
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("DEBITED"));
        // At least: this context's status and dispatch jobs call the same rail meanwhile, for transfers
        // other test classes left in the shared database. RailGuardTest pins the exact count.
        assertThat(breaker.getMetrics().getNumberOfFailedCalls()).as("three attempts").isGreaterThanOrEqualTo(3);
        assertThat(retries("failed_with_retry") - givenUp).isGreaterThanOrEqualTo(1);

        GhipssRail.noFaults();
        awaitStatus(json(sent, "$.id"), "COMPLETED");
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("75.00");
        assertThat(meters.find("paylink.rails.dispatch").tags("rail", "ghipss", "outcome", "sent").counter())
                .isNotNull();
    }

    @Test
    void theBreakerOpensAndParkedTransfersGoOutWhenItCloses() {
        GhipssRail.faults("{\"failureRate\": 1}");
        UUID wallet = accounts.newWallet(amaLogin, "1000.00");
        List<String> ids = new ArrayList<>();
        while (breaker.getState() != CircuitBreaker.State.OPEN && ids.size() < 10) {
            ids.add(json(bank(wallet, "10.00"), "$.id"));
        }
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
        long refusedBefore = breaker.getMetrics().getNumberOfNotPermittedCalls();

        long start = System.nanoTime();
        MvcTestResult whileOpen = bank(wallet, "10.00");
        ids.add(json(whileOpen, "$.id"));

        assertThat(whileOpen).hasStatus(202).bodyJson()
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("DEBITED"));
        assertThat(Duration.ofNanos(System.nanoTime() - start)).as("no waiting on a rail that is down")
                .isLessThan(Duration.ofSeconds(1));
        assertThat(breaker.getMetrics().getNumberOfNotPermittedCalls()).isGreaterThan(refusedBefore);
        assertThat(meters.get("resilience4j.circuitbreaker.state").tags("name", "ghipss", "state", "open")
                .gauge().value()).isEqualTo(1);

        GhipssRail.noFaults();
        for (String id : ids) {
            awaitStatus(id, "COMPLETED");
        }
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(accounts.balance(wallet)).isEqualByComparingTo(String.valueOf(1000 - 10 * ids.size()) + ".00");
    }

    @Test
    void aRefusalIsNeitherRetriedNorCountedAgainstTheRail() {
        UUID wallet = accounts.newWallet(amaLogin, "100.00");

        MvcTestResult refused = post("""
                {"type": "BANK", "sourceAccountId": "%s", "destinationBankCode": "300301",
                 "destinationAccountNumber": "1010000000037", "amount": 5}""".formatted(wallet));

        assertThat(refused).hasStatus(202).bodyJson()
                .hasPathSatisfying("$.status", v -> v.assertThat().isEqualTo("REVERSED"));
        assertThat(breaker.getMetrics().getNumberOfFailedCalls()).isZero();
        assertThat(accounts.balance(wallet)).isEqualByComparingTo("100.00");
    }

    private double retries(String kind) {
        return meters.get("resilience4j.retry.calls").tags("name", "ghipss", "kind", kind).functionCounter().count();
    }

    private MvcTestResult bank(UUID wallet, String amount) {
        return post("""
                {"type": "BANK", "sourceAccountId": "%s", "destinationBankCode": "%s",
                 "destinationAccountNumber": "%s", "amount": %s}""".formatted(wallet, BANK, ACCOUNT, amount));
    }

    private MvcTestResult post(String body) {
        return mvc.post().uri("/transfers").header("Authorization", "Bearer " + ama)
                .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private MvcTestResult awaitStatus(String id, String status) {
        return await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(250))
                .until(() -> mvc.get().uri("/transfers/" + id).header("Authorization", "Bearer " + ama).exchange(),
                        r -> status.equals(json(r, "$.status")));
    }

    private static <T> T json(MvcTestResult result, String path) {
        return JsonPath.read(new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8), path);
    }
}
