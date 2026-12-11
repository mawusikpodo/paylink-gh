package gh.paylink.account.domain;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import java.math.BigDecimal;
import java.math.RoundingMode;

/** Rules for GHS amounts: positive, at most two decimal places, never a double. */
public final class Money {

    public static final String CURRENCY = "GHS";
    public static final int SCALE = 2;

    private Money() {
    }

    /** Returns {@code amount} at scale 2, or rejects it if it is not a valid positive GHS amount. */
    public static BigDecimal requirePositive(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            throw new PayLinkException(ErrorCode.VALIDATION_FAILED, "Amount must be greater than zero");
        }
        try {
            return amount.setScale(SCALE, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException e) {
            throw new PayLinkException(ErrorCode.VALIDATION_FAILED, "Amount must have at most two decimal places");
        }
    }
}
