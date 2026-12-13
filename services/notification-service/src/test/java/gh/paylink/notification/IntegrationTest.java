package gh.paylink.notification;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

/**
 * Base for integration tests: notification-service against real Postgres, Kafka, auth-service and
 * account-service. Retries are quick here (0.2 s, 0.4 s, 0.8 s) and account-service gets 1 s to answer.
 */
// A real server, so the management port (and its /admin/deadletters) listens.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1",
        "management.server.port=0",
        // Never the developer's deploy/.env.
        "spring.config.import=",
        "spring.security.oauth2.client.registration.account-service.client-secret="
                + Containers.NOTIFICATION_SERVICE_SECRET,
        "spring.http.clients.read-timeout=1s",
        "paylink.notifications.retry.delay-ms=200",
        "paylink.notifications.retry.multiplier=2",
        "paylink.notifications.retry.max-delay-ms=800"})
public abstract class IntegrationTest {

    protected static final UUID FUNDING = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Autowired
    protected KafkaTemplate<String, String> kafka;

    @Autowired
    protected JdbcClient jdbc;

    @DynamicPropertySource
    static void containers(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", Containers.POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", Containers.POSTGRES::getUsername);
        registry.add("spring.datasource.password", Containers.POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", Containers.KAFKA::getBootstrapServers);
        registry.add("paylink.notifications.account-service.url", () -> Containers.url(Containers.ACCOUNT_SERVICE));
        registry.add("spring.security.oauth2.client.provider.paylink-auth.token-uri",
                () -> Containers.url(Containers.AUTH_SERVICE) + "/oauth2/token");
    }

    /** A customer's wallet in the real account-service. */
    public record Wallet(UUID id, UUID owner, String phoneNumber) {
    }

    record Created(UUID id) {
    }

    record Token(String access_token) {
    }

    /** One SMS row of notification_db. */
    public record Sms(String kind, UUID accountId, String maskedPhone, String text) {
    }

    protected static Wallet newWallet() {
        UUID owner = UUID.randomUUID();
        String phone = "+2332" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
        UUID id = accounts().post().uri("/accounts")
                .headers(h -> h.setBearerAuth(serviceToken("onboarding-service", Containers.ONBOARDING_SERVICE_SECRET,
                        "accounts.write")))
                .body(Map.of("fullName", "Notification Test", "phoneNumber", phone, "authUserId", owner))
                .retrieve().body(Created.class).id();
        return new Wallet(id, owner, phone);
    }

    protected static void fund(Wallet wallet, String amount) {
        accounts().post().uri("/internal/postings")
                .headers(h -> h.setBearerAuth(serviceToken("transfer-service", Containers.TRANSFER_SERVICE_SECRET,
                        "internal.postings")))
                .body(Map.of("transferId", UUID.randomUUID(), "debitAccountId", FUNDING,
                        "creditAccountId", wallet.id(), "amount", new BigDecimal(amount)))
                .retrieve().toBodilessEntity();
    }

    /** A transfer event as transfer-service's outbox writes it ({@code docs/api/transfer-events.md}). */
    protected static String event(UUID eventId, UUID transferId, String type, String status, UUID source,
                                  UUID destination, Instant occurredAt) {
        return """
                {"eventId": "%s", "eventType": "TransferStatusChanged", "schemaVersion": 1, "transferId": "%s",
                 "type": "%s", "status": "%s", "previousStatus": null, "sourceAccountId": "%s",
                 "destinationAccountId": %s, "amount": "50.00", "currency": "GHS", "occurredAt": "%s"}"""
                .formatted(eventId, transferId, type, status, source,
                        destination == null ? "null" : "\"" + destination + "\"", occurredAt);
    }

    protected void publish(UUID key, String value) throws Exception {
        kafka.send("transfer-events", key.toString(), value).get(10, TimeUnit.SECONDS);
    }

    protected List<Sms> sms(UUID transferId) {
        return jdbc.sql("""
                        SELECT kind, account_id, masked_phone, text FROM sms_message WHERE transfer_id = :transfer
                        ORDER BY id""")
                .param("transfer", transferId)
                .query((rs, n) -> new Sms(rs.getString("kind"), rs.getObject("account_id", UUID.class),
                        rs.getString("masked_phone"), rs.getString("text")))
                .list();
    }

    protected int processed(UUID eventId) {
        return jdbc.sql("SELECT count(*) FROM processed_event WHERE event_id = :event").param("event", eventId)
                .query(Integer.class).single();
    }

    protected static RestClient accounts() {
        return RestClient.create(Containers.url(Containers.ACCOUNT_SERVICE));
    }

    /** A fresh Client Credentials token from the real auth-service. */
    protected static String serviceToken(String clientId, String secret, String scope) {
        LinkedMultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("scope", scope);
        return RestClient.create(Containers.url(Containers.AUTH_SERVICE)).post().uri("/oauth2/token")
                .headers(h -> h.setBasicAuth(clientId, secret))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve().body(Token.class).access_token();
    }
}
