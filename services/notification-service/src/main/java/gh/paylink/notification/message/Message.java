package gh.paylink.notification.message;

import java.util.UUID;

/** One SMS to the holder of {@code accountId}. The text holds no name, phone number or balance. */
public record Message(MessageKind kind, UUID accountId, String text) {
}
