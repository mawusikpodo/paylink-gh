package gh.paylink.notification.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A {@code TransferStatusChanged} event, version 1 ({@code docs/api/transfer-events.md}). Only the fields
 * notifications need; others are ignored, as the contract asks of consumers.
 *
 * @param destinationAccountId the wallet credited by a WALLET transfer; null for MOMO and BANK, and in events
 *                             written before the field was added (#57)
 */
public record TransferEvent(
        UUID eventId,
        UUID transferId,
        String type,
        String status,
        UUID sourceAccountId,
        @Nullable UUID destinationAccountId,
        BigDecimal amount,
        String currency,
        Instant occurredAt) {

    public static final String EVENT_TYPE = "TransferStatusChanged";
    public static final int SCHEMA_VERSION = 1;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** @throws UnreadableEventException for anything but a version 1 transfer event with every field it needs */
    public static TransferEvent parse(@Nullable String json) {
        if (json == null) {
            throw new UnreadableEventException("Empty record");
        }
        JsonNode node;
        try {
            node = JSON.readTree(json);
        } catch (JacksonException e) {
            throw new UnreadableEventException("Not JSON: " + e.getOriginalMessage(), e);
        }
        if (!EVENT_TYPE.equals(text(node, "eventType"))) {
            throw new UnreadableEventException("Not a " + EVENT_TYPE + " event: " + text(node, "eventType"));
        }
        if (node.path("schemaVersion").asInt(-1) != SCHEMA_VERSION) {
            throw new UnreadableEventException("Schema version " + node.path("schemaVersion") + " is not "
                    + SCHEMA_VERSION + "; deploy a notification-service that reads it");
        }
        try {
            String destination = text(node, "destinationAccountId");
            return new TransferEvent(
                    UUID.fromString(required(node, "eventId")),
                    UUID.fromString(required(node, "transferId")),
                    required(node, "type"),
                    required(node, "status"),
                    UUID.fromString(required(node, "sourceAccountId")),
                    destination == null ? null : UUID.fromString(destination),
                    new BigDecimal(required(node, "amount")),
                    required(node, "currency"),
                    Instant.parse(required(node, "occurredAt")));
        } catch (IllegalArgumentException | java.time.format.DateTimeParseException e) {
            throw new UnreadableEventException("A field cannot be read: " + e.getMessage(), e);
        }
    }

    private static String required(JsonNode node, String field) {
        String value = text(node, field);
        if (value == null || value.isBlank()) {
            throw new UnreadableEventException("Missing " + field);
        }
        return value;
    }

    private static @Nullable String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asString();
    }
}
