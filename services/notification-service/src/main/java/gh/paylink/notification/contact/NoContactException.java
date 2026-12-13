package gh.paylink.notification.contact;

import java.util.UUID;

/** account-service has no customer behind this account (unknown, or a system account). A retry cannot fix it. */
public class NoContactException extends RuntimeException {

    public NoContactException(UUID accountId) {
        super("account-service has no contact for account " + accountId);
    }
}
