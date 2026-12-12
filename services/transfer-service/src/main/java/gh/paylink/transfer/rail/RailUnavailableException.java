package gh.paylink.transfer.rail;

/**
 * No clear answer from the rail: the transfer may or may not be recorded there. {@code retryable}
 * says whether trying again soon could help (a timeout or a 5xx), as opposed to a breaker that is
 * open, a full bulkhead or a credentials problem (#55).
 */
public class RailUnavailableException extends RuntimeException {

    private final boolean retryable;

    public RailUnavailableException(String message, Throwable cause) {
        this(message, cause, true);
    }

    public RailUnavailableException(String message, Throwable cause, boolean retryable) {
        super(message, cause);
        this.retryable = retryable;
    }

    public boolean retryable() {
        return retryable;
    }
}
