package gh.paylink.transfer.rail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import gh.paylink.transfer.GhipssRail;
import gh.paylink.transfer.IntegrationTest;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * #73: one round of the dispatch job goes through every due DEBITED transfer, page after page, sending
 * them in parallel, and sends nothing while the rail's breaker is open. The job is only run by the test.
 * <p>
 * Other test classes' contexts share the database and run their own dispatch jobs, so the assertions
 * hold whichever job sends a transfer first: only ever faster, and only ever out of DEBITED.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "paylink.resilience.dispatch-interval=1h",
        "paylink.resilience.dispatch-after=200ms",
        "paylink.resilience.dispatch-batch-size=3",
        "paylink.resilience.rails.ghipss.sliding-window=10"})
class RailDispatchJobIT extends IntegrationTest {

    private static final int TRANSFERS = 12;
    private static final Duration LATENCY = Duration.ofMillis(600);

    @DynamicPropertySource
    static void ghipss(DynamicPropertyRegistry registry) {
        registry.add("paylink.rails.ghipss.url", GhipssRail::url);
    }

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private RailDispatchJob job;

    @Autowired
    private RailGuards guards;

    @Autowired
    private MeterRegistry meters;

    private final UUID amaLogin = UUID.randomUUID();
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
    void aRoundSendsEveryPageInParallel() throws Exception {
        List<String> parked = parked(TRANSFERS);
        GhipssRail.noFaults();
        breaker.reset();
        // Every call now takes 600 ms: twelve one at a time would take over 7 s.
        GhipssRail.faults("{\"latencyRate\": 1, \"latency\": \"%dms\"}".formatted(LATENCY.toMillis()));
        Thread.sleep(300);
        double before = dispatched();

        long start = System.nanoTime();
        job.dispatchDebited();
        Duration round = Duration.ofNanos(System.nanoTime() - start);

        assertThat(dispatched() - before).as("more than one page of three in one round").isGreaterThan(3);
        assertThat(statuses(parked)).as("none left waiting").doesNotContain("DEBITED");
        // Five at a time takes about three latencies (1.8 s); one at a time, twelve (7.2 s). The bound
        // sits well between, at two thirds of one at a time: a slow CI runner took 3.64 s.
        assertThat(round).as("sent five at a time (half the bulkhead of ten), not one at a time")
                .isLessThan(LATENCY.multipliedBy(TRANSFERS * 2L / 3));
    }

    @Test
    void nothingIsSentWhileTheBreakerIsOpen() throws Exception {
        // The rail stays down, so another context's job cannot send it either.
        List<String> parked = parked(1);
        breaker.transitionToOpenState();
        Thread.sleep(300);
        double before = dispatched();

        job.dispatchDebited();

        assertThat(dispatched()).as("no ghipss call from this round").isEqualTo(before);
        assertThat(statuses(parked)).containsOnly("DEBITED");
    }

    /** Transfers the rail did not take: it answers 503 to everything while they are sent. */
    private List<String> parked(int count) throws Exception {
        GhipssRail.faults("{\"failureRate\": 1}");
        UUID wallet = accounts.newWallet(amaLogin, "1000.00");
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String body = mvc.post().uri("/transfers")
                    .header("Authorization", "Bearer " + TOKENS.customer(amaLogin))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {"type": "BANK", "sourceAccountId": "%s", "destinationBankCode": "300302",
                             "destinationAccountNumber": "2020000000014", "amount": 10.00}""".formatted(wallet))
                    .exchange().getResponse().getContentAsString();
            ids.add(com.jayway.jsonpath.JsonPath.read(body, "$.id"));
        }
        await().atMost(Duration.ofSeconds(5)).until(() -> statuses(ids).stream().allMatch("DEBITED"::equals));
        return ids;
    }

    private double dispatched() {
        return meters.find("paylink.rails.dispatch").tag("rail", "ghipss").counters().stream()
                .mapToDouble(Counter::count).sum();
    }

    private List<String> statuses(List<String> ids) {
        return jdbc.sql("SELECT status FROM transfer WHERE id IN (:ids)")
                .param("ids", ids.stream().map(UUID::fromString).toList())
                .query(String.class).list();
    }
}
