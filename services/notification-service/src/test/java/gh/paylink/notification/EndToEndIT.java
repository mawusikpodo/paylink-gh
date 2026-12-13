package gh.paylink.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

/** #57 end to end: a wallet transfer in the real transfer-service reaches both customers by SMS through Kafka. */
class EndToEndIT extends IntegrationTest {

    @Test
    void aWalletTransferTextsBothCustomers() {
        Wallet ama = newWallet();
        Wallet kofi = newWallet();
        fund(ama, "100.00");

        ResponseEntity<Void> sent = RestClient.create(Containers.url(Containers.TRANSFER_SERVICE)).post().uri("/transfers")
                .headers(h -> h.setBearerAuth(Containers.TOKENS.customer(ama.owner())))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .body(Map.of("sourceAccountId", ama.id(), "destinationAccountId", kofi.id(), "amount", "25.00"))
                .retrieve().toBodilessEntity();
        URI location = sent.getHeaders().getLocation();
        assertThat(sent.getStatusCode().value()).isEqualTo(201);
        UUID transfer = UUID.fromString(location.getPath().substring(location.getPath().lastIndexOf('/') + 1));

        // The outbox publishes within a second or so; transfer-service creates the topic on its first event.
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> assertThat(sms(transfer))
                .extracting(Sms::kind, Sms::accountId)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("SENT", ama.id()),
                        org.assertj.core.groups.Tuple.tuple("RECEIVED", kofi.id())));
        assertThat(sms(transfer).getFirst().text()).startsWith("PayLink: GHS 25.00 sent.");
    }
}
