package gh.paylink.transfer.domain;

import static gh.paylink.transfer.domain.TransferStatus.COMPLETED;
import static gh.paylink.transfer.domain.TransferStatus.DEBITED;
import static gh.paylink.transfer.domain.TransferStatus.FAILED;
import static gh.paylink.transfer.domain.TransferStatus.PENDING;
import static gh.paylink.transfer.domain.TransferStatus.REVERSED;
import static gh.paylink.transfer.domain.TransferStatus.SENT;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class TransferStatusTest {

    /** The design note's diagram, written out. Any change to the state machine must change this too. */
    private static final Map<TransferStatus, Set<TransferStatus>> ALLOWED = Map.of(
            PENDING, EnumSet.of(DEBITED, FAILED),
            DEBITED, EnumSet.of(SENT, REVERSED),
            SENT, EnumSet.of(COMPLETED, REVERSED),
            COMPLETED, EnumSet.noneOf(TransferStatus.class),
            FAILED, EnumSet.noneOf(TransferStatus.class),
            REVERSED, EnumSet.noneOf(TransferStatus.class));

    static Stream<Arguments> everyPair() {
        return Stream.of(TransferStatus.values())
                .flatMap(from -> Stream.of(TransferStatus.values()).map(to -> Arguments.of(from, to)));
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("everyPair")
    void onlyDesignedTransitionsAreAllowed(TransferStatus from, TransferStatus to) {
        assertThat(from.canMoveTo(to)).isEqualTo(ALLOWED.get(from).contains(to));
    }

    @Test
    void terminalStatesAreCompletedFailedAndReversed() {
        assertThat(Stream.of(TransferStatus.values()).filter(TransferStatus::isTerminal))
                .containsExactlyInAnyOrder(COMPLETED, FAILED, REVERSED);
    }

    @Test
    void noStatusMovesToItself() {
        assertThat(TransferStatus.values()).allSatisfy(s -> assertThat(s.canMoveTo(s)).isFalse());
    }
}
