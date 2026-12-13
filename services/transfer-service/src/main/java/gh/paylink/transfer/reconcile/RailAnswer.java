package gh.paylink.transfer.reconcile;

import java.time.Duration;
import org.jspecify.annotations.Nullable;

/**
 * What a rail says about a SENT transfer when asked (#58), and what reconciliation does about it.
 *
 * @param result        the rail's answer
 * @param railReference the rail's id for the payout, when it knows it
 * @param reason        why it failed, for {@link Result#FAILED}
 */
public record RailAnswer(Result result, @Nullable String railReference, @Nullable String reason) {

    public enum Result { PAID, FAILED, PROCESSING, UNKNOWN }

    public enum Action { COMPLETE, REVERSE, WAIT, FLAG }

    public static final RailAnswer UNKNOWN = new RailAnswer(Result.UNKNOWN, null, null);

    /**
     * The rule. A rail that has accepted a payout and then does not know it, or that has given no
     * result for {@code flagAfter}, is a case for a person: the money may have been paid, so it is
     * neither reversed nor sent again.
     *
     * @param sentFor             how long the transfer has been SENT
     * @param ourRailReference    the rail id stored when the rail accepted it, if any
     */
    public Action action(Duration sentFor, Duration flagAfter, @Nullable String ourRailReference) {
        if (ourRailReference != null && railReference != null && !ourRailReference.equals(railReference)) {
            return Action.FLAG;
        }
        return switch (result) {
            case PAID -> Action.COMPLETE;
            case FAILED -> Action.REVERSE;
            case UNKNOWN -> Action.FLAG;
            case PROCESSING -> sentFor.compareTo(flagAfter) >= 0 ? Action.FLAG : Action.WAIT;
        };
    }

    /** The reason stored with a flag. */
    public String flagReason(@Nullable String ourRailReference) {
        if (ourRailReference != null && railReference != null && !ourRailReference.equals(railReference)) {
            return "RAIL_REFERENCE_MISMATCH";
        }
        return result == Result.UNKNOWN ? "UNKNOWN_TO_RAIL" : "NO_RAIL_RESULT";
    }
}
