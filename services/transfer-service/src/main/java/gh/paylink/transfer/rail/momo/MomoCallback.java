package gh.paylink.transfer.rail.momo;

import java.util.UUID;

/** A settled payout as momo-simulator reports it. {@code reference} is PayLink's transfer id. */
public record MomoCallback(String reference, String kind, String status, String reason, UUID financialTransactionId,
                           String amount, String currency) {

    public boolean paid() {
        return "SUCCESSFUL".equals(status);
    }

    public boolean failed() {
        return "FAILED".equals(status);
    }
}
