package gh.paylink.transfer.rail.momo;

/** The rail answered 4xx: it refused the payout outright, so nothing will be paid. */
public class MomoRejectedException extends RuntimeException {

    private final String reason;

    public MomoRejectedException(String reason, String detail) {
        super("momo-simulator refused the payout: " + reason + (detail == null ? "" : " (" + detail + ")"));
        this.reason = reason;
    }

    public String reason() {
        return reason;
    }
}
