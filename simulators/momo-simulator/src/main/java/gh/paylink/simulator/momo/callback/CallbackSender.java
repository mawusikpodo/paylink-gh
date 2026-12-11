package gh.paylink.simulator.momo.callback;

import gh.paylink.simulator.momo.config.MomoProperties;
import gh.paylink.simulator.momo.payment.Transaction;
import gh.paylink.simulator.momo.payment.TransactionStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends each settled result to the client's callback URL, signed. A 2xx answer delivers it; anything
 * else is retried with a doubling wait, then given up. The duplicate-callback fault sends a delivered
 * result a second time, byte for byte, as real operators sometimes do.
 */
@Component
public class CallbackSender {

    private static final Logger log = LoggerFactory.getLogger(CallbackSender.class);
    private static final int BATCH = 20;
    /** How long a leased callback is left alone by other job runs while this one sends it. */
    private static final Duration LEASE = Duration.ofSeconds(30);

    private final TransactionStore store;
    private final MomoProperties properties;
    private final JsonMapper json;
    private final Clock clock;
    private final RestClient http;

    public CallbackSender(TransactionStore store, MomoProperties properties, JsonMapper json, Clock clock,
                          RestClient.Builder http) {
        this.store = store;
        this.properties = properties;
        this.json = json;
        this.clock = clock;
        this.http = http.build();
    }

    @Scheduled(fixedDelayString = "${paylink.momo.poll-interval}")
    public void sendDue() {
        Instant now = clock.instant();
        for (Transaction settled : store.leaseDueCallbacks(now, now.plus(LEASE), BATCH)) {
            send(settled);
        }
    }

    private void send(Transaction settled) {
        String body = json.writeValueAsString(CallbackPayload.of(settled));
        if (!post(settled, body)) {
            int attempts = settled.callbackAttempts() + 1;
            if (attempts >= properties.callbackMaxAttempts()) {
                store.callbackAbandoned(settled.id());
                log.warn("Gave up the callback for {} {} after {} attempts", settled.kind(), settled.reference(), attempts);
            } else {
                Duration wait = properties.callbackRetryDelay().multipliedBy(1L << (attempts - 1));
                store.callbackFailed(settled.id(), clock.instant().plus(wait));
            }
            return;
        }
        int sent = 1;
        if (settled.duplicateCallback() && post(settled, body)) {
            sent = 2;
        }
        store.callbackDelivered(settled.id(), sent);
        log.info("Callback for {} {} delivered{}", settled.kind(), settled.reference(), sent == 2 ? " twice" : "");
    }

    private boolean post(Transaction settled, String body) {
        String signature = WebhookSignature.header(properties.webhookSecret(), clock.instant().getEpochSecond(), body);
        try {
            http.post()
                    .uri(properties.callbackUrl())
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(WebhookSignature.HEADER, signature)
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();
            return true;
        } catch (RestClientException e) {
            log.info("Callback for {} {} failed: {}", settled.kind(), settled.reference(), e.getMessage());
            return false;
        }
    }
}
