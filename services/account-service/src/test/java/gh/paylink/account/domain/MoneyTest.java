package gh.paylink.account.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import java.math.BigDecimal;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MoneyTest {

    @ParameterizedTest
    @ValueSource(strings = {"0.01", "1", "1.5", "999999.99"})
    void acceptsPositiveAmountsAndNormalisesToTwoDecimals(String value) {
        BigDecimal amount = Money.requirePositive(new BigDecimal(value));
        assertThat(amount.scale()).isEqualTo(2);
        assertThat(amount).isEqualByComparingTo(value);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "0.00", "-1", "1.001", "0.005"})
    void rejectsZeroNegativeAndSubPesewaAmounts(String value) {
        assertThatThrownBy(() -> Money.requirePositive(new BigDecimal(value)))
                .isInstanceOfSatisfying(PayLinkException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION_FAILED));
    }

    @org.junit.jupiter.api.Test
    void rejectsNull() {
        assertThatThrownBy(() -> Money.requirePositive(null)).isInstanceOf(PayLinkException.class);
    }
}
