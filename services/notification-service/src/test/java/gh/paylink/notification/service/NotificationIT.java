package gh.paylink.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import gh.paylink.notification.IntegrationTest;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** #57: events on transfer-events become SMS, once, with numbers from the real account-service. */
@ExtendWith(OutputCaptureExtension.class)
class NotificationIT extends IntegrationTest {

    private static final Duration WAIT = Duration.ofSeconds(30);

    @Autowired
    private MeterRegistry meters;

    @Test
    void aCompletedWalletTransferTextsTheSenderAndTheRecipient(CapturedOutput output) throws Exception {
        Wallet ama = newWallet();
        Wallet kofi = newWallet();
        UUID transfer = UUID.randomUUID();

        publish(transfer, event(UUID.randomUUID(), transfer, "WALLET", "COMPLETED", ama.id(), kofi.id(), Instant.now()));

        await().atMost(WAIT).untilAsserted(() -> assertThat(sms(transfer)).hasSize(2));
        String ref = transfer.toString().substring(0, 8).toUpperCase();
        assertThat(sms(transfer)).containsExactly(
                new Sms("SENT", ama.id(), masked(ama), "PayLink: GHS 50.00 sent. Ref " + ref + "."),
                new Sms("RECEIVED", kofi.id(), masked(kofi), "PayLink: GHS 50.00 received. Ref " + ref + "."));
        assertThat(output.getAll())
                .as("the simulated sender logged both, numbers masked")
                .contains("to " + masked(ama) + ": PayLink: GHS 50.00 sent", "to " + masked(kofi))
                .doesNotContain(ama.phoneNumber(), kofi.phoneNumber(), ama.phoneNumber().substring(4));
    }

    @Test
    void aRepeatedEventSendsNothingNew() throws Exception {
        Wallet ama = newWallet();
        UUID transfer = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        String event = event(eventId, transfer, "MOMO", "COMPLETED", ama.id(), null, Instant.now());
        double duplicatesBefore = meters.counter("paylink.notifications.skipped", "reason", "duplicate").count();

        publish(transfer, event);
        await().atMost(WAIT).untilAsserted(() -> assertThat(sms(transfer)).hasSize(1));
        publish(transfer, event); // the outbox resending after a lost acknowledgement
        publish(transfer, event);

        await().atMost(WAIT).untilAsserted(() -> assertThat(
                meters.counter("paylink.notifications.skipped", "reason", "duplicate").count())
                .isGreaterThanOrEqualTo(duplicatesBefore + 2));
        assertThat(sms(transfer)).hasSize(1);
        assertThat(processed(eventId)).isOne();
    }

    @Test
    void aPayoutTellsOnlyTheSenderAndAReversalSaysTheMoneyIsBack() throws Exception {
        Wallet ama = newWallet();
        UUID paid = UUID.randomUUID();
        UUID reversed = UUID.randomUUID();

        publish(paid, event(UUID.randomUUID(), paid, "MOMO", "COMPLETED", ama.id(), null, Instant.now()));
        publish(reversed, event(UUID.randomUUID(), reversed, "BANK", "REVERSED", ama.id(), null, Instant.now()));

        await().atMost(WAIT).untilAsserted(() -> {
            assertThat(sms(paid)).extracting(Sms::kind, Sms::accountId).containsExactly(
                    org.assertj.core.groups.Tuple.tuple("SENT", ama.id()));
            assertThat(sms(reversed)).extracting(Sms::kind).containsExactly("RETURNED");
        });
        assertThat(sms(reversed).getFirst().text()).contains("could not be paid and is back in your wallet");
    }

    @Test
    void stepsInBetweenAndOldEventsSendNothing() throws Exception {
        Wallet ama = newWallet();
        Wallet kofi = newWallet();
        UUID key = UUID.randomUUID(); // one key, one partition: handled in this order
        UUID pending = UUID.randomUUID();
        UUID failed = UUID.randomUUID();
        UUID old = UUID.randomUUID();
        UUID marker = UUID.randomUUID();

        publish(key, event(UUID.randomUUID(), pending, "WALLET", "PENDING", ama.id(), kofi.id(), Instant.now()));
        publish(key, event(UUID.randomUUID(), failed, "WALLET", "FAILED", ama.id(), kofi.id(), Instant.now()));
        publish(key, event(UUID.randomUUID(), old, "WALLET", "COMPLETED", ama.id(), kofi.id(),
                Instant.now().minus(Duration.ofDays(2))));
        publish(key, event(UUID.randomUUID(), marker, "MOMO", "COMPLETED", ama.id(), null, Instant.now()));

        await().atMost(WAIT).untilAsserted(() -> assertThat(sms(marker)).hasSize(1));
        assertThat(sms(pending)).isEmpty();
        assertThat(sms(failed)).isEmpty();
        assertThat(sms(old)).as("two days old: nobody wants that text now").isEmpty();
    }

    private static String masked(Wallet wallet) {
        String phone = wallet.phoneNumber();
        return phone.substring(0, 4) + "*****" + phone.substring(phone.length() - 4);
    }
}
