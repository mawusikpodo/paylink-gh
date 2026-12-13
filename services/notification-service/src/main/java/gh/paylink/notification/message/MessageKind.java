package gh.paylink.notification.message;

/** Why a customer is told something: the {@code kind} tag on {@code paylink.notifications.sent}. */
public enum MessageKind {
    /** Money left their wallet and arrived. */
    SENT,
    /** Money reached their wallet from another PayLink wallet. */
    RECEIVED,
    /** A payout failed on the rail and the money is back in their wallet. */
    RETURNED
}
