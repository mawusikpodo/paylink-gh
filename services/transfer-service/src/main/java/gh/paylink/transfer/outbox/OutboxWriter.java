package gh.paylink.transfer.outbox;

import gh.paylink.common.correlation.CorrelationId;
import gh.paylink.transfer.domain.TransferStatusChanged;
import java.sql.Timestamp;
import org.slf4j.MDC;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stores each {@link TransferStatusChanged} as an outbox row. Spring Data publishes the events inside
 * the transaction that saves the transfer, and {@code MANDATORY} makes that a rule: an event raised
 * outside a transaction fails the save instead of going missing.
 */
@Component
public class OutboxWriter {

    private final JdbcClient jdbc;
    private final TransferEvents events;
    private final OutboxProperties properties;

    public OutboxWriter(JdbcClient jdbc, TransferEvents events, OutboxProperties properties) {
        this.jdbc = jdbc;
        this.events = events;
        this.properties = properties;
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void on(TransferStatusChanged event) {
        jdbc.sql("""
                        INSERT INTO outbox (event_id, aggregate_id, topic, event_type, payload, correlation_id, created_at)
                        VALUES (:eventId, :transferId, :topic, :eventType, CAST(:payload AS jsonb), :correlationId, :createdAt)""")
                .param("eventId", event.eventId())
                .param("transferId", event.transferId())
                .param("topic", properties.topic())
                .param("eventType", TransferStatusChanged.EVENT_TYPE)
                .param("payload", events.toJson(event))
                // The request's ID, so a consumer's logs join the request's; null from a scheduled job.
                .param("correlationId", MDC.get(CorrelationId.MDC_KEY))
                .param("createdAt", Timestamp.from(event.occurredAt()))
                .update();
    }
}
