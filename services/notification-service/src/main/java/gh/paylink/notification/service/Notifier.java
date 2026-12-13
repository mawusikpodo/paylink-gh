package gh.paylink.notification.service;

import gh.paylink.notification.NotificationProperties;
import gh.paylink.notification.contact.ContactClient;
import gh.paylink.notification.event.TransferEvent;
import gh.paylink.notification.message.Message;
import gh.paylink.notification.message.Messages;
import gh.paylink.notification.message.PhoneNumbers;
import gh.paylink.notification.sms.SmsSender;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Turns one transfer event into its SMS, once. The event id and the messages are written in one transaction:
 * a repeated event finds its id and sends nothing; a crash before the commit leaves neither, so the
 * redelivery sends. Phone numbers are fetched before the transaction, so no connection waits on account-service.
 */
@Service
public class Notifier {

    public enum Outcome {
        /** The messages were sent. */
        SENT,
        /** This event was handled before. */
        DUPLICATE,
        /** The event is not one customers are told about. */
        NOTHING_TO_SEND,
        /** Older than {@code paylink.notifications.max-age}. */
        TOO_OLD
    }

    private static final Logger log = LoggerFactory.getLogger(Notifier.class);

    private final ContactClient contacts;
    private final SmsSender sms;
    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final MeterRegistry meters;
    private final NotificationProperties properties;
    private final Clock clock;

    public Notifier(ContactClient contacts, SmsSender sms, JdbcClient jdbc, TransactionTemplate transaction,
                    MeterRegistry meters, NotificationProperties properties, Clock clock) {
        this.contacts = contacts;
        this.sms = sms;
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.meters = meters;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * @throws gh.paylink.notification.contact.NoContactException          an account with no customer: not retried
     * @throws gh.paylink.notification.contact.ContactUnavailableException account-service gave no answer: retried
     */
    public Outcome handle(TransferEvent event) {
        List<Message> messages = Messages.of(event);
        if (messages.isEmpty()) {
            return Outcome.NOTHING_TO_SEND;
        }
        Instant now = clock.instant();
        if (event.occurredAt().isBefore(now.minus(properties.maxAge()))) {
            log.info("Event {} for transfer {} is from {}, older than {}: nothing sent", event.eventId(),
                    event.transferId(), event.occurredAt(), properties.maxAge());
            skipped("too_old");
            return Outcome.TOO_OLD;
        }
        if (handledBefore(event)) {
            return duplicate(event);
        }
        Map<Message, String> phones = new LinkedHashMap<>();
        for (Message message : messages) {
            phones.put(message, contacts.phoneNumber(message.accountId()));
        }
        Boolean sent = transaction.execute(status -> {
            int inserted = jdbc.sql("""
                            INSERT INTO processed_event (event_id, transfer_id, processed_at) VALUES (:event, :transfer, :at)
                            ON CONFLICT (event_id) DO NOTHING""")
                    .param("event", event.eventId())
                    .param("transfer", event.transferId())
                    .param("at", Timestamp.from(now))
                    .update();
            if (inserted == 0) {
                return false; // handled at the same moment by another consumer
            }
            phones.forEach((message, phone) -> {
                sms.send(phone, message.text(), event.eventId() + ":" + message.kind());
                jdbc.sql("""
                                INSERT INTO sms_message (event_id, transfer_id, kind, account_id, masked_phone, text, sent_at)
                                VALUES (:event, :transfer, :kind, :account, :phone, :text, :at)""")
                        .param("event", event.eventId())
                        .param("transfer", event.transferId())
                        .param("kind", message.kind().name())
                        .param("account", message.accountId())
                        .param("phone", PhoneNumbers.mask(phone))
                        .param("text", message.text())
                        .param("at", Timestamp.from(now))
                        .update();
            });
            return true;
        });
        if (!Boolean.TRUE.equals(sent)) {
            return duplicate(event);
        }
        messages.forEach(m -> meters.counter("paylink.notifications.sent", "kind", m.kind().name().toLowerCase())
                .increment());
        log.info("Sent {} for transfer {} (event {})", messages.stream().map(Message::kind).toList(),
                event.transferId(), event.eventId());
        return Outcome.SENT;
    }

    private boolean handledBefore(TransferEvent event) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM processed_event WHERE event_id = :event)")
                .param("event", event.eventId()).query(Boolean.class).single();
    }

    private Outcome duplicate(TransferEvent event) {
        log.info("Event {} for transfer {} was handled before: nothing sent", event.eventId(), event.transferId());
        skipped("duplicate");
        return Outcome.DUPLICATE;
    }

    private void skipped(String reason) {
        meters.counter("paylink.notifications.skipped", "reason", reason).increment();
    }
}
