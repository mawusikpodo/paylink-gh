package gh.paylink.transfer.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.transfer.domain.TransferStatus;
import gh.paylink.transfer.domain.TransferStatusChanged;
import gh.paylink.transfer.domain.TransferType;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The event JSON matches the published schema, docs/api/transfer-events.v1.schema.json. */
class TransferEventsTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Path SCHEMA = Path.of("../../docs/api/transfer-events.v1.schema.json");

    private final TransferEvents events = new TransferEvents(JSON);

    private final TransferStatusChanged created = new TransferStatusChanged(UUID.randomUUID(), UUID.randomUUID(),
            TransferType.MOMO, TransferStatus.PENDING, null, UUID.randomUUID(), null, new BigDecimal("150.00"), "GHS",
            Instant.parse("2026-12-13T10:15:30.123456Z"));

    @Test
    void theJsonHasExactlyTheSchemasFields() {
        JsonNode schema = JSON.readTree(SCHEMA.toFile());
        JsonNode event = JSON.readTree(events.toJson(created));

        assertThat(names(event)).isEqualTo(names(schema.get("properties")));
        assertThat(schema.get("additionalProperties").asBoolean()).isFalse();
        Set<String> required = new HashSet<>();
        schema.get("required").forEach(n -> required.add(n.asString()));
        assertThat(required).isEqualTo(names(schema.get("properties")));
        assertThat(schema.get("properties").get("schemaVersion").get("const").asInt())
                .isEqualTo(TransferEvents.SCHEMA_VERSION);
    }

    @Test
    void valuesAreStringsAConsumerCannotMisread() {
        JsonNode event = JSON.readTree(events.toJson(created));

        assertThat(event.get("eventType").asString()).isEqualTo("TransferStatusChanged");
        assertThat(event.get("schemaVersion").asInt()).isEqualTo(1);
        assertThat(event.get("status").asString()).isEqualTo("PENDING");
        assertThat(event.get("previousStatus").isNull()).isTrue();
        assertThat(event.get("destinationAccountId").isNull()).as("not a wallet transfer").isTrue();
        assertThat(event.get("amount").isString()).isTrue();
        assertThat(event.get("amount").asString()).isEqualTo("150.00");
        assertThat(event.get("occurredAt").asString()).isEqualTo("2026-12-13T10:15:30.123456Z");
    }

    @Test
    void enumsInTheSchemaListEveryStatusAndType() {
        JsonNode properties = JSON.readTree(SCHEMA.toFile()).get("properties");
        Set<String> statuses = new HashSet<>();
        properties.get("status").get("enum").forEach(n -> statuses.add(n.asString()));
        Set<String> types = new HashSet<>();
        properties.get("type").get("enum").forEach(n -> types.add(n.asString()));

        assertThat(statuses).containsExactlyInAnyOrder(
                java.util.Arrays.stream(TransferStatus.values()).map(Enum::name).toArray(String[]::new));
        assertThat(types).containsExactlyInAnyOrder(
                java.util.Arrays.stream(TransferType.values()).map(Enum::name).toArray(String[]::new));
    }

    private static Set<String> names(JsonNode object) {
        return new HashSet<>(object.propertyNames());
    }
}
