package gh.paylink.transfer.rail.momo;

/** No clear answer from the rail (timeout, 5xx, no token): the payout may or may not be recorded. */
public class MomoUnavailableException extends RuntimeException {

    public MomoUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
