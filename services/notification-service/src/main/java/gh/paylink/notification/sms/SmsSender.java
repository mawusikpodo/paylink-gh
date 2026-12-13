package gh.paylink.notification.sms;

/**
 * Sends one SMS. A real provider (Hubtel, mNotify) gets {@code idempotencyKey} as its own, so a message
 * sent just before a crash is not sent again when the event is handled again.
 */
public interface SmsSender {

    void send(String phoneNumber, String text, String idempotencyKey);
}
