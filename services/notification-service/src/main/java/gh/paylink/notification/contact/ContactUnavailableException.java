package gh.paylink.notification.contact;

/** No clear answer from account-service or auth-service (down, slow, an error). Retried, then dead-lettered. */
public class ContactUnavailableException extends RuntimeException {

    public ContactUnavailableException(String message) {
        super(message);
    }
}
