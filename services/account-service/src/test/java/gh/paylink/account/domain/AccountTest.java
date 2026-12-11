package gh.paylink.account.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AccountTest {

    private final Account wallet = Account.openWallet(UUID.randomUUID());

    @Test
    void newWalletIsActiveGhsWithZeroBalance() {
        assertThat(wallet.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(wallet.getCurrency()).isEqualTo("GHS");
        assertThat(wallet.getAvailableBalance()).isEqualByComparingTo("0.00");
    }

    @Test
    void creditThenDebitReturnsTheNewBalance() {
        assertThat(wallet.credit(new BigDecimal("100.00"))).isEqualByComparingTo("100.00");
        assertThat(wallet.debit(new BigDecimal("40.50"))).isEqualByComparingTo("59.50");
    }

    @Test
    void walletCanBeEmptiedExactly() {
        wallet.credit(new BigDecimal("25.00"));
        assertThat(wallet.debit(new BigDecimal("25.00"))).isEqualByComparingTo("0.00");
    }

    @Test
    void walletCannotGoNegative() {
        wallet.credit(new BigDecimal("10.00"));
        assertThatThrownBy(() -> wallet.debit(new BigDecimal("10.01")))
                .isInstanceOfSatisfying(PayLinkException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.INSUFFICIENT_FUNDS));
        assertThat(wallet.getAvailableBalance()).isEqualByComparingTo("10.00");
    }

    @Test
    void systemAccountMayGoNegative() {
        Account funding = Account.openSystem("FUNDING");
        assertThat(funding.debit(new BigDecimal("500.00"))).isEqualByComparingTo("-500.00");
    }

    @Test
    void frozenAccountRejectsDebitsAndCredits() {
        wallet.credit(new BigDecimal("10.00"));
        wallet.freeze();
        assertThatThrownBy(() -> wallet.debit(BigDecimal.ONE))
                .isInstanceOfSatisfying(PayLinkException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.ACCOUNT_NOT_ACTIVE));
        assertThatThrownBy(() -> wallet.credit(BigDecimal.ONE))
                .isInstanceOfSatisfying(PayLinkException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.ACCOUNT_NOT_ACTIVE));
    }
}
