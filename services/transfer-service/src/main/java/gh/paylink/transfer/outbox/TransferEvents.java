package gh.paylink.transfer.outbox;

import gh.paylink.transfer.domain.TransferStatusChanged;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The JSON of a transfer event, version {@value #SCHEMA_VERSION}. The schema is
 * docs/api/transfer-events.v1.schema.json; {@code TransferEventsTest} keeps the two in step. A change
 * that removes or renames a field, or changes a meaning, is a new version (docs/api/transfer-events.md).
 */
@Component
public class TransferEvents {

    public static final int SCHEMA_VERSION = 1;

    private final JsonMapper json;

    public TransferEvents(JsonMapper json) {
        this.json = json;
    }

    public String toJson(TransferStatusChanged event) {
        return json.writeValueAsString(fields(event));
    }

    static Map<String, Object> fields(TransferStatusChanged event) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("eventId", event.eventId().toString());
        fields.put("eventType", TransferStatusChanged.EVENT_TYPE);
        fields.put("schemaVersion", SCHEMA_VERSION);
        fields.put("transferId", event.transferId().toString());
        fields.put("type", event.type().name());
        fields.put("status", event.status().name());
        fields.put("previousStatus", event.previousStatus() == null ? null : event.previousStatus().name());
        fields.put("sourceAccountId", event.sourceAccountId().toString());
        fields.put("destinationAccountId",
                event.destinationAccountId() == null ? null : event.destinationAccountId().toString());
        // A string, so no consumer reads money as a binary floating-point number.
        fields.put("amount", event.amount().toPlainString());
        fields.put("currency", event.currency());
        fields.put("occurredAt", event.occurredAt().toString());
        return fields;
    }
}
