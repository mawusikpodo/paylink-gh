package gh.paylink.transfer.web;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.common.correlation.CorrelationId;
import gh.paylink.transfer.Containers;
import gh.paylink.transfer.IntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * One correlation ID follows a transfer from transfer-service into account-service, and both
 * services log it as a JSON field. The full gate, through the gateway, is #30.
 */
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class CorrelationIdIT extends IntegrationTest {

    @Autowired
    private MockMvcTester mvc;

    @Test
    void oneIdAppearsInTheResponseAndInBothServicesLogs(CapturedOutput output) throws InterruptedException {
        UUID amaLogin = UUID.randomUUID();
        UUID ama = accounts.newWallet(amaLogin, "50.00");
        UUID kofi = accounts.newWallet();
        String id = "it-" + UUID.randomUUID();

        MvcTestResult result = mvc.post().uri("/transfers")
                .header(CorrelationId.HEADER, id)
                .header("Authorization", "Bearer " + TOKENS.customer(amaLogin))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"sourceAccountId": "%s", "destinationAccountId": "%s", "amount": 10.00}"""
                        .formatted(ama, kofi))
                .exchange();

        assertThat(result).hasStatus(201).hasHeader(CorrelationId.HEADER, id);
        String transferId = result.getResponse().getHeader("Location").replaceAll(".*/", "");
        String field = "\"" + CorrelationId.MDC_KEY + "\":\"" + id + "\"";

        assertThat(linesMentioning(output.getOut(), transferId))
                .as("transfer-service logs the transfer as JSON with the correlation ID")
                .anySatisfy(line -> assertThat(line).startsWith("{").contains(field).contains("completed"));
        assertThat(accountServiceLinesMentioning(transferId))
                .as("account-service logs the posting with the same correlation ID")
                .anySatisfy(line -> assertThat(line).startsWith("{").contains(field).contains("applied"));
    }

    @Test
    void aRequestWithoutAnIdGetsOneBack() {
        assertThat(mvc.get().uri("/transfers/" + UUID.randomUUID())
                .header("Authorization", "Bearer " + TOKENS.admin(UUID.randomUUID())).exchange())
                .hasStatus(404)
                .headers().satisfies(h -> assertThat(UUID.fromString(h.getFirst(CorrelationId.HEADER))).isNotNull());
    }

    private static List<String> linesMentioning(String log, String text) {
        return log.lines().filter(line -> line.contains(text)).toList();
    }

    /** Container logs arrive through Docker, so allow them a moment. */
    private static List<String> accountServiceLinesMentioning(String text) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
        List<String> lines = linesMentioning(Containers.ACCOUNT_SERVICE.getLogs(), text);
        while (lines.isEmpty() && Instant.now().isBefore(deadline)) {
            Thread.sleep(200);
            lines = linesMentioning(Containers.ACCOUNT_SERVICE.getLogs(), text);
        }
        return lines;
    }
}
