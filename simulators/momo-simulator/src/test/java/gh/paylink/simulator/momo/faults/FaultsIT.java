package gh.paylink.simulator.momo.faults;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.awaitility.Awaitility.await;

import gh.paylink.simulator.momo.CallbackReceiver.Received;
import gh.paylink.simulator.faults.Faults;
import gh.paylink.simulator.momo.IntegrationTest;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** #50: each fault, set through /admin/faults on the management port, does what it says. */
class FaultsIT extends IntegrationTest {

    @Autowired
    JdbcClient jdbc;

    @Test
    void faultSettingsLiveOnTheManagementPortOnly() throws Exception {
        assertThat(adminGet("/admin/faults").body()).contains("\"failureRate\":0.0");

        HttpResponse<String> changed = adminPost("/admin/faults", """
                {"failureRate": 0.15, "timeoutRate": 0.05, "latencyRate": 0.1, "latency": "2s"}""");
        assertThat(changed.statusCode()).isEqualTo(200);
        assertThat(faults.current()).isEqualTo(new Faults(0.15, 0.05, 0.1, Duration.ofSeconds(2), 0, 0));
        assertThat(adminPost("/admin/faults", "{\"rejectionRate\": 1.5}").statusCode()).isEqualTo(400);
        assertThat(adminPost("/admin/faults", "{\"lostCallbackRate\": 0.5}").statusCode()).isEqualTo(200);
        assertThat(faults.current().lostCallbackRate()).isEqualTo(0.5);
        assertThat(faults.current().rejectionRate()).isZero();

        HttpResponse<String> reset = http.send(HttpRequest.newBuilder(admin("/admin/faults")).DELETE().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(reset.statusCode()).isEqualTo(200);
        assertThat(faults.current()).isEqualTo(Faults.NONE);

        assertThat(adminGet("/admin/health").statusCode()).isEqualTo(200);
        assertThat(get("/admin/faults", CLIENT).statusCode()).isEqualTo(404);
        assertThat(get("/actuator/health", null).statusCode()).isEqualTo(404);
    }

    /** #131: each change through the switch leaves one row, a refused one included. */
    @Test
    void everyChangeOfTheSwitchIsAudited() throws Exception {
        long before = auditRows();

        assertThat(adminPost("/admin/faults", "{\"failureRate\": 0.131}").statusCode()).isEqualTo(200);
        assertThat(auditRows()).isEqualTo(before + 1);
        var change = lastAuditRow();
        assertThat(change).containsEntry("action", "FAULTS_CHANGE").containsEntry("target", "faults")
                .containsEntry("outcome", "SUCCEEDED");
        assertThat((String) change.get("actor")).isEqualTo("management-port@127.0.0.1");
        assertThat((String) change.get("detail")).startsWith("now Faults[failureRate=0.131,").contains("; was Faults[");

        assertThat(adminPost("/admin/faults", "{\"timeoutRate\": 2}").statusCode()).isEqualTo(400);
        assertThat(lastAuditRow()).containsEntry("outcome", "FAILED");

        http.send(HttpRequest.newBuilder(admin("/admin/faults")).DELETE().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(lastAuditRow()).containsEntry("action", "FAULTS_RESET").containsEntry("outcome", "SUCCEEDED");
        assertThat(auditRows()).isEqualTo(before + 3);
    }

    private long auditRows() {
        return jdbc.sql("SELECT count(*) FROM audit_log").query(Long.class).single();
    }

    private java.util.Map<String, Object> lastAuditRow() {
        return jdbc.sql("SELECT actor, action, target, outcome, detail FROM audit_log ORDER BY id DESC LIMIT 1")
                .query().singleRow();
    }

    @Test
    void aFailureIs503AndRecordsNothing() throws Exception {
        String reference = newReference();
        faults.set(new Faults(1, 0, 0, Duration.ZERO, 0, 0));

        HttpResponse<String> response = post("/disbursements", CLIENT, payment(reference, newMsisdn(), "10"));

        assertThat(response.statusCode()).isEqualTo(503);
        assertThat((String) json(response, "$.code")).isEqualTo("SERVICE_UNAVAILABLE");
        faults.set(Faults.NONE);
        assertThat(get("/disbursements/" + reference, CLIENT).statusCode()).isEqualTo(404);
    }

    @Test
    void aTimeoutRecordsTheRequestThenHoldsTheAnswer() throws Exception {
        String reference = newReference();
        faults.set(new Faults(0, 1, 0, Duration.ZERO, 0, 0));
        HttpRequest impatient = HttpRequest.newBuilder(api("/disbursements"))
                .header("Authorization", "Bearer " + CLIENT)
                .header("Content-Type", "application/json")
                .timeout(Duration.ofMillis(500))
                .POST(HttpRequest.BodyPublishers.ofString(payment(reference, newMsisdn(), "10")))
                .build();

        assertThatExceptionOfType(HttpTimeoutException.class)
                .isThrownBy(() -> http.send(impatient, HttpResponse.BodyHandlers.ofString()));

        // The client does not know, but the payment is on its way: asking again finds it.
        faults.set(Faults.NONE);
        await().atMost(Duration.ofSeconds(5)).until(() -> get("/disbursements/" + reference, CLIENT).statusCode() == 200);
        awaitCallbacks(reference, 1);
    }

    @Test
    void latencyDelaysTheAnswer() throws Exception {
        faults.set(new Faults(0, 0, 1, Duration.ofMillis(700), 0, 0));
        long start = System.nanoTime();

        HttpResponse<String> response = post("/disbursements", CLIENT, payment(newReference(), newMsisdn(), "10"));

        assertThat(response.statusCode()).isEqualTo(202);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofMillis(700));
    }

    @Test
    void aRejectionSettlesAsFailedWithAReason() throws Exception {
        String payout = newReference();
        String collection = newReference();
        faults.set(new Faults(0, 0, 0, Duration.ZERO, 1, 0));

        post("/disbursements", CLIENT, payment(payout, newMsisdn(), "10"));
        post("/collections", CLIENT, payment(collection, newMsisdn(), "10"));

        assertThat(awaitCallbacks(payout, 1).getFirst().body()).contains("\"status\":\"FAILED\"", "\"reason\":\"PAYEE_NOT_FOUND\"");
        assertThat(awaitCallbacks(collection, 1).getFirst().body()).contains("\"status\":\"FAILED\"", "\"reason\":\"PAYER_DECLINED\"");
        assertThat((String) json(get("/disbursements/" + payout, CLIENT), "$.reason")).isEqualTo("PAYEE_NOT_FOUND");
    }

    @Test
    void aDuplicateCallbackSendsTheSameResultTwice() throws Exception {
        String reference = newReference();
        faults.set(new Faults(0, 0, 0, Duration.ZERO, 0, 1));

        post("/disbursements", CLIENT, payment(reference, newMsisdn(), "10"));

        List<Received> callbacks = awaitCallbacks(reference, 2);
        assertThat(callbacks).hasSize(2);
        assertThat(callbacks.get(1).body()).isEqualTo(callbacks.get(0).body());
        assertThat(callbackColumn(reference, "callbacks_sent")).isEqualTo(2);
    }

    @Test
    void aRefusedCallbackIsRetried() throws Exception {
        String reference = newReference();
        CALLBACKS.failFor(reference, 2);

        post("/disbursements", CLIENT, payment(reference, newMsisdn(), "10"));

        List<Received> callbacks = awaitCallbacks(reference, 3);
        assertThat(callbacks).extracting(Received::accepted).containsExactly(false, false, true);
        await().atMost(Duration.ofSeconds(2)).until(() -> "DELIVERED".equals(callbackStatus(reference)));
        assertThat(callbackColumn(reference, "callback_attempts")).isEqualTo(3);
    }

    @Test
    void aCallbackRefusedEveryTimeIsGivenUp() throws Exception {
        String reference = newReference();
        CALLBACKS.failFor(reference, 100);

        post("/disbursements", CLIENT, payment(reference, newMsisdn(), "10"));

        await().atMost(Duration.ofSeconds(10)).until(() -> "ABANDONED".equals(callbackStatus(reference)));
        assertThat(CALLBACKS.callbacksFor(reference)).hasSize(3); // callback-max-attempts
    }

    @Test
    void aLostCallbackIsNeverSentButTheStatusQueryKnowsTheResult() throws Exception {
        String reference = newReference();
        faults.set(new Faults(0, 0, 0, Duration.ZERO, 0, 0, 1));

        post("/disbursements", CLIENT, payment(reference, newMsisdn(), "10"));

        await().atMost(Duration.ofSeconds(10))
                .until(() -> "SUCCESSFUL".equals(json(get("/disbursements/" + reference, CLIENT), "$.status")));
        assertThat(callbackStatus(reference)).isEqualTo("ABANDONED");
        Thread.sleep(1000); // a callback would have gone out within the poll interval
        assertThat(CALLBACKS.callbacksFor(reference)).isEmpty();
        assertThat(callbackColumn(reference, "callbacks_sent")).isZero();
    }

    private List<Received> awaitCallbacks(String reference, int count) {
        return await().atMost(Duration.ofSeconds(10))
                .until(() -> CALLBACKS.callbacksFor(reference), callbacks -> callbacks.size() >= count);
    }

    private String callbackStatus(String reference) {
        return jdbc.sql("SELECT callback_status FROM momo_transaction WHERE reference = ?").param(reference)
                .query(String.class).single();
    }

    private int callbackColumn(String reference, String column) {
        return jdbc.sql("SELECT " + column + " FROM momo_transaction WHERE reference = ?").param(reference)
                .query(Integer.class).single();
    }

    private HttpResponse<String> adminGet(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(admin(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> adminPost(String path, String json) throws Exception {
        return http.send(HttpRequest.newBuilder(admin(path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
