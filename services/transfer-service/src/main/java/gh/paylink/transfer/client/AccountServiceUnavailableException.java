package gh.paylink.transfer.client;

/**
 * account-service did not give an answer (timeout, connection error or 5xx). The posting may or
 * may not have been applied, so callers must not treat this as a failed debit.
 */
public class AccountServiceUnavailableException extends RuntimeException {

    public AccountServiceUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
