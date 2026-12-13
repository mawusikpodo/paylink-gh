package gh.paylink.notification.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TransferEventTest {

    static String json(String status, String type, String destination) {
        return """
                {"eventId": "%s", "eventType": "TransferStatusChanged", "schemaVersion": 1,
                 "transferId": "5d2f9a7c-1b2e-4c3d-8e4f-5a6b7c8d9e0f", "type": "%s", "status": "%s",
                 "previousStatus": "SENT", "sourceAccountId": "3f6c2b1a-9d84-4c7e-a5f0-6e2d1b8c4a97",
                 "destinationAccountId": %s, "amount": "50.00", "currency": "GHS",
                 "occurredAt": "2026-12-13T10:15:30.123456Z", "someFieldAddedLater": true}"""
                .formatted(UUID.randomUUID(), type, status, destination);
    }

    @Test
    void readsAVersionOneEventAndIgnoresFieldsItDoesNotKnow() {
        TransferEvent event = TransferEvent.parse(json("COMPLETED", "WALLET", "\"0b9d2c1e-7a54-4f3b-9c8d-1e2f3a4b5c6d\""));

        assertThat(event.transferId()).isEqualTo(UUID.fromString("5d2f9a7c-1b2e-4c3d-8e4f-5a6b7c8d9e0f"));
        assertThat(event.status()).isEqualTo("COMPLETED");
        assertThat(event.destinationAccountId()).isEqualTo(UUID.fromString("0b9d2c1e-7a54-4f3b-9c8d-1e2f3a4b5c6d"));
        assertThat(event.amount()).isEqualByComparingTo("50.00");
        assertThat(event.occurredAt()).isEqualTo(Instant.parse("2026-12-13T10:15:30.123456Z"));
    }

    @Test
    void aMissingDestinationIsNoDestination() {
        String before57 = json("COMPLETED", "MOMO", "null").replace("\"destinationAccountId\": null, ", "");

        assertThat(TransferEvent.parse(before57).destinationAccountId()).isNull();
        assertThat(TransferEvent.parse(json("COMPLETED", "MOMO", "null")).destinationAccountId()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"not json", "[]", "{}", "{\"eventType\": \"TransferStatusChanged\", \"schemaVersion\": 2}",
            "{\"eventType\": \"SomethingElse\", \"schemaVersion\": 1}"})
    void anythingElseIsUnreadable(String value) {
        assertThatThrownBy(() -> TransferEvent.parse(value)).isInstanceOf(UnreadableEventException.class);
    }

    @Test
    void aMissingOrBrokenFieldIsUnreadable() {
        assertThatThrownBy(() -> TransferEvent.parse(json("COMPLETED", "WALLET", "null").replace("\"amount\": \"50.00\", ", "")))
                .isInstanceOf(UnreadableEventException.class).hasMessageContaining("amount");
        assertThatThrownBy(() -> TransferEvent.parse(json("COMPLETED", "WALLET", "\"not-a-uuid\"")))
                .isInstanceOf(UnreadableEventException.class);
        assertThatThrownBy(() -> TransferEvent.parse(null)).isInstanceOf(UnreadableEventException.class);
    }
}
