package gh.paylink.transfer.domain;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * The transfer state machine. Every allowed transition is listed here and nowhere else:
 *
 * <pre>
 * PENDING  -> DEBITED | FAILED
 * DEBITED  -> SENT | REVERSED
 * SENT     -> COMPLETED | REVERSED
 * COMPLETED, FAILED, REVERSED are terminal
 * </pre>
 */
public enum TransferStatus {
    PENDING,
    DEBITED,
    SENT,
    COMPLETED,
    FAILED,
    REVERSED;

    public Set<TransferStatus> next() {
        return switch (this) {
            case PENDING -> EnumSet.of(DEBITED, FAILED);
            case DEBITED -> EnumSet.of(SENT, REVERSED);
            case SENT -> EnumSet.of(COMPLETED, REVERSED);
            case COMPLETED, FAILED, REVERSED -> Collections.emptySet();
        };
    }

    public boolean canMoveTo(TransferStatus target) {
        return next().contains(target);
    }

    public boolean isTerminal() {
        return next().isEmpty();
    }
}
