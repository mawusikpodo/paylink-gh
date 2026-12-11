package gh.paylink.transfer.domain;

import java.util.UUID;

/** A programming error: code tried a transition the state machine does not allow. */
public class IllegalTransitionException extends IllegalStateException {

    public IllegalTransitionException(UUID transferId, TransferStatus from, TransferStatus to) {
        super("Transfer " + transferId + " cannot move from " + from + " to " + to);
    }
}
