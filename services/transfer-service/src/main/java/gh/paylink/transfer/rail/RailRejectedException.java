package gh.paylink.transfer.rail;

/** The rail answered 4xx: it refused the payout outright, so nothing will be paid. */
public class RailRejectedException extends RuntimeException {

    private final String reason;

    public RailRejectedException(String reason, String detail) {
        super("The rail refused the transfer: " + reason + (detail == null ? "" : " (" + detail + ")"));
        this.reason = reason;
    }

    public String reason() {
        return reason;
    }
}
