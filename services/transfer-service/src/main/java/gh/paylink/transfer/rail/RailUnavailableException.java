package gh.paylink.transfer.rail;

/** No clear answer from the rail (timeout, 5xx, no token): the payout may or may not be recorded. */
public class RailUnavailableException extends RuntimeException {

    public RailUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
