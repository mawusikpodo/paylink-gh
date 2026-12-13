package gh.paylink.transfer.reconcile;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.transfer.reconcile.RailAnswer.Action;
import gh.paylink.transfer.reconcile.RailAnswer.Result;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** #58: what reconciliation does with each answer from a rail about a SENT transfer. */
class RailAnswerTest {

    private static final Duration FLAG_AFTER = Duration.ofMinutes(30);
    private static final Duration SENT_FOR = Duration.ofMinutes(6);

    @Test
    void paidCompletesAndFailedReverses() {
        assertThat(answer(Result.PAID, "r1").action(SENT_FOR, FLAG_AFTER, "r1")).isEqualTo(Action.COMPLETE);
        assertThat(answer(Result.FAILED, "r1").action(SENT_FOR, FLAG_AFTER, "r1")).isEqualTo(Action.REVERSE);
    }

    @Test
    void stillProcessingWaitsUntilTheFlagAge() {
        RailAnswer processing = answer(Result.PROCESSING, "r1");

        assertThat(processing.action(SENT_FOR, FLAG_AFTER, "r1")).isEqualTo(Action.WAIT);
        assertThat(processing.action(Duration.ofMinutes(29), FLAG_AFTER, "r1")).isEqualTo(Action.WAIT);
        assertThat(processing.action(FLAG_AFTER, FLAG_AFTER, "r1")).isEqualTo(Action.FLAG);
        assertThat(processing.flagReason("r1")).isEqualTo("NO_RAIL_RESULT");
    }

    @Test
    void aRailThatDoesNotKnowAnAcceptedPayoutIsFlaggedAtOnce() {
        assertThat(RailAnswer.UNKNOWN.action(SENT_FOR, FLAG_AFTER, "r1")).isEqualTo(Action.FLAG);
        assertThat(RailAnswer.UNKNOWN.flagReason("r1")).isEqualTo("UNKNOWN_TO_RAIL");
    }

    @Test
    void anotherRailIdIsFlaggedWhateverItsResult() {
        for (Result result : Result.values()) {
            RailAnswer other = answer(result, "r2");
            if (result != Result.UNKNOWN) {
                assertThat(other.action(SENT_FOR, FLAG_AFTER, "r1")).as(result.name()).isEqualTo(Action.FLAG);
                assertThat(other.flagReason("r1")).isEqualTo("RAIL_REFERENCE_MISMATCH");
            }
        }
    }

    @Test
    void withoutOurRailIdTheResultDecides() {
        assertThat(answer(Result.PAID, "r2").action(SENT_FOR, FLAG_AFTER, null)).isEqualTo(Action.COMPLETE);
    }

    private static RailAnswer answer(Result result, String railReference) {
        return new RailAnswer(result, railReference, result == Result.FAILED ? "PAYEE_NOT_FOUND" : null);
    }
}
