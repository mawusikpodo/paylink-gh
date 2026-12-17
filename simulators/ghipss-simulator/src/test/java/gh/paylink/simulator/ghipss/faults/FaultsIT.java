package gh.paylink.simulator.ghipss.faults;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.awaitility.Awaitility.await;

import gh.paylink.simulator.faults.Faults;
import gh.paylink.simulator.ghipss.IntegrationTest;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** #51: the faults shared with momo-simulator work here too, through /admin/faults on the management port. */
class FaultsIT extends IntegrationTest {

    @Test
    void faultSettingsLiveOnTheManagementPortOnly() throws Exception {
        HttpResponse<String> changed = http.send(HttpRequest.newBuilder(admin("/admin/faults"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"rejectionRate\": 0.25}")).build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(changed.statusCode()).isEqualTo(200);
        assertThat(faults.current().rejectionRate()).isEqualTo(0.25);
        assertThat(get("/admin/faults", CLIENT).statusCode()).isEqualTo(404);
        // #131: the change is on record.
        assertThat(jdbc.sql("SELECT action || ' ' || outcome || ' ' || actor FROM audit_log ORDER BY id DESC LIMIT 1")
                .query(String.class).single()).isEqualTo("FAULTS_CHANGE SUCCEEDED management-port@127.0.0.1");
        assertThat(jdbc.sql("SELECT detail FROM audit_log ORDER BY id DESC LIMIT 1").query(String.class).single())
                .contains("rejectionRate=0.25");
    }

    @Autowired
    JdbcClient jdbc;

    @Test
    void aFailureIs503AndRecordsNothing() throws Exception {
        String reference = newReference();
        faults.set(new Faults(1, 0, 0, Duration.ZERO, 0, 0));

        HttpResponse<String> response = post("/transfers", CLIENT, transfer(reference, BANK, ACCOUNT, "10"));

        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(get("/accounts/" + BANK + "/" + ACCOUNT, CLIENT).statusCode()).isEqualTo(503);
        faults.set(Faults.NONE);
        assertThat(get("/transfers/" + reference, CLIENT).statusCode()).isEqualTo(404);
    }

    @Test
    void aTimeoutRecordsTheTransferThenHoldsTheAnswer() throws Exception {
        String reference = newReference();
        faults.set(new Faults(0, 1, 0, Duration.ZERO, 0, 0));
        HttpRequest impatient = HttpRequest.newBuilder(api("/transfers"))
                .header("Authorization", "Bearer " + CLIENT)
                .header("Content-Type", "application/json")
                .timeout(Duration.ofMillis(500))
                .POST(HttpRequest.BodyPublishers.ofString(transfer(reference, BANK, ACCOUNT, "10")))
                .build();

        assertThatExceptionOfType(HttpTimeoutException.class)
                .isThrownBy(() -> http.send(impatient, HttpResponse.BodyHandlers.ofString()));

        faults.set(Faults.NONE);
        await().atMost(Duration.ofSeconds(5)).until(() -> "SETTLED".equals(statusOf(reference)));
    }

    @Test
    void aRejectionSettlesAsRejectedWithAReason() throws Exception {
        String reference = newReference();
        faults.set(new Faults(0, 0, 0, Duration.ZERO, 1, 0));

        post("/transfers", CLIENT, transfer(reference, BANK, ACCOUNT, "10"));

        await().atMost(Duration.ofSeconds(5)).until(() -> "REJECTED".equals(statusOf(reference)));
        assertThat((String) json(get("/transfers/" + reference, CLIENT), "$.reason")).isEqualTo("BENEFICIARY_BANK_DECLINED");
    }

    @Test
    void latencySlowsNameEnquiryToo() throws Exception {
        faults.set(new Faults(0, 0, 1, Duration.ofMillis(600), 0, 0));
        long start = System.nanoTime();

        assertThat(get("/accounts/" + BANK + "/" + ACCOUNT, CLIENT).statusCode()).isEqualTo(200);

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofMillis(600));
    }

    private String statusOf(String reference) throws Exception {
        HttpResponse<String> response = get("/transfers/" + reference, CLIENT);
        return response.statusCode() == 200 ? json(response, "$.status") : null;
    }
}
