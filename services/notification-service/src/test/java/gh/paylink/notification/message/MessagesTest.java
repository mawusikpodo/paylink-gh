package gh.paylink.notification.message;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.notification.event.TransferEvent;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MessagesTest {

    private static final UUID TRANSFER = UUID.fromString("5d2f9a7c-1b2e-4c3d-8e4f-5a6b7c8d9e0f");
    private static final UUID AMA = UUID.randomUUID();
    private static final UUID KOFI = UUID.randomUUID();

    private static TransferEvent event(String type, String status, UUID destination) {
        return new TransferEvent(UUID.randomUUID(), TRANSFER, type, status, AMA, destination, new BigDecimal("50"), "GHS",
                Instant.now());
    }

    @Test
    void aCompletedWalletTransferTellsBothSides() {
        assertThat(Messages.of(event("WALLET", "COMPLETED", KOFI))).containsExactly(
                new Message(MessageKind.SENT, AMA, "PayLink: GHS 50.00 sent. Ref 5D2F9A7C."),
                new Message(MessageKind.RECEIVED, KOFI, "PayLink: GHS 50.00 received. Ref 5D2F9A7C."));
    }

    @ParameterizedTest
    @ValueSource(strings = {"MOMO", "BANK"})
    void aCompletedPayoutTellsOnlyTheSender(String type) {
        assertThat(Messages.of(event(type, "COMPLETED", null)))
                .containsExactly(new Message(MessageKind.SENT, AMA, "PayLink: GHS 50.00 sent. Ref 5D2F9A7C."));
    }

    @Test
    void aReversedPayoutTellsTheSenderTheMoneyIsBack() {
        assertThat(Messages.of(event("MOMO", "REVERSED", null))).containsExactly(new Message(MessageKind.RETURNED, AMA,
                "PayLink: GHS 50.00 could not be paid and is back in your wallet. Ref 5D2F9A7C."));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "DEBITED", "SENT", "FAILED"})
    void everyOtherStatusSendsNothing(String status) {
        assertThat(Messages.of(event("WALLET", status, KOFI))).isEmpty();
    }

    @Test
    void theTextFitsOneSmsAndNamesNobody() {
        assertThat(Messages.of(event("MOMO", "REVERSED", null)).getFirst().text()).hasSizeLessThanOrEqualTo(160)
                .doesNotContain(AMA.toString(), "+233");
    }
}
