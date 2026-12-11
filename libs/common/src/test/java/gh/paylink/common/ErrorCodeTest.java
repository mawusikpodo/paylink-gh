package gh.paylink.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class ErrorCodeTest {

    @Test
    void everyCodeMapsToAnErrorStatus() {
        assertThat(ErrorCode.values())
                .allSatisfy(code -> assertThat(code.httpStatus()).isBetween(400, 599));
    }

    @Test
    void everyCodeHasATitle() {
        assertThat(ErrorCode.values()).allSatisfy(code -> assertThat(code.title()).isNotBlank());
    }

    @Test
    void onlyRateLimitsAndOutagesAreRetryable() {
        assertThat(Arrays.stream(ErrorCode.values()).filter(ErrorCode::isRetryable))
                .containsExactlyInAnyOrder(ErrorCode.RATE_LIMITED, ErrorCode.RAIL_UNAVAILABLE, ErrorCode.SERVICE_UNAVAILABLE);
    }

    @Test
    void businessRuleFailuresAreNotRetryable() {
        assertThat(ErrorCode.INSUFFICIENT_FUNDS.isRetryable()).isFalse();
        assertThat(ErrorCode.IDEMPOTENCY_KEY_REUSED.isRetryable()).isFalse();
    }
}
