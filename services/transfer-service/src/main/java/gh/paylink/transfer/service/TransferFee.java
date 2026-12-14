package gh.paylink.transfer.service;

import gh.paylink.transfer.domain.TransferType;
import java.math.BigDecimal;
import java.math.RoundingMode;

/** The fee for a transfer: free between wallets, a percentage with a floor and a cap on the rails. */
public final class TransferFee {

    private static final BigDecimal SMALL = new BigDecimal("100.00");
    private static final BigDecimal LARGE = new BigDecimal("5000.00");

    private TransferFee() {
    }

    public static BigDecimal of(TransferType type, BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
        BigDecimal rate;
        BigDecimal floor;
        BigDecimal cap;
        switch (type) {
            case WALLET -> {
                return BigDecimal.ZERO.setScale(2);
            }
            case MOMO -> {
                rate = amount.compareTo(SMALL) <= 0 ? new BigDecimal("0.0075") : new BigDecimal("0.0050");
                floor = new BigDecimal("0.50");
                cap = new BigDecimal("20.00");
            }
            case BANK -> {
                rate = amount.compareTo(LARGE) >= 0 ? new BigDecimal("0.0025") : new BigDecimal("0.0040");
                floor = new BigDecimal("1.00");
                cap = new BigDecimal("50.00");
            }
            default -> throw new IllegalArgumentException("unknown type " + type);
        }
        BigDecimal fee = amount.multiply(rate).setScale(2, RoundingMode.HALF_UP);
        if (fee.compareTo(floor) < 0) {
            fee = floor;
        }
        if (fee.compareTo(cap) > 0) {
            fee = cap;
        }
        return fee;
    }

    /** What the sender pays in all. */
    public static BigDecimal total(TransferType type, BigDecimal amount) {
        return amount.add(of(type, amount));
    }

    /** Whether a balance covers the amount and its fee. */
    public static boolean affordable(TransferType type, BigDecimal amount, BigDecimal balance) {
        return balance != null && balance.compareTo(total(type, amount)) >= 0;
    }
}
