package gh.paylink.notification.message;

import gh.paylink.notification.event.TransferEvent;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What each transfer event tells whom ({@code docs/design/notifications.md}). Only a completed or reversed
 * transfer sends anything: a refused one was refused in the API answer, and the steps in between are not news.
 * A MoMo or bank recipient is not a PayLink customer; their operator tells them.
 */
public final class Messages {

    private Messages() {
    }

    public static List<Message> of(TransferEvent event) {
        String amount = event.currency() + " " + event.amount().setScale(2, RoundingMode.UNNECESSARY).toPlainString();
        String ref = reference(event);
        List<Message> messages = new ArrayList<>();
        switch (event.status()) {
            case "COMPLETED" -> {
                messages.add(new Message(MessageKind.SENT, event.sourceAccountId(),
                        "PayLink: %s sent. Ref %s.".formatted(amount, ref)));
                if ("WALLET".equals(event.type()) && event.destinationAccountId() != null) {
                    messages.add(new Message(MessageKind.RECEIVED, event.destinationAccountId(),
                            "PayLink: %s received. Ref %s.".formatted(amount, ref)));
                }
            }
            case "REVERSED" -> messages.add(new Message(MessageKind.RETURNED, event.sourceAccountId(),
                    "PayLink: %s could not be paid and is back in your wallet. Ref %s.".formatted(amount, ref)));
            default -> {
                // PENDING, DEBITED, SENT, FAILED: nothing to tell.
            }
        }
        return List.copyOf(messages);
    }

    /** The first 8 characters of the transfer id: enough to find it in the app. */
    static String reference(TransferEvent event) {
        return event.transferId().toString().substring(0, 8).toUpperCase(Locale.ROOT);
    }
}
