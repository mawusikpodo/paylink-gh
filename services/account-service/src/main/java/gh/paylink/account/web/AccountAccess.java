package gh.paylink.account.web;

import gh.paylink.account.domain.AccountRepository;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Used in {@code @PreAuthorize}: is the caller the customer who owns this account? */
@Component("accountAccess")
public class AccountAccess {

    private final AccountRepository accounts;

    public AccountAccess(AccountRepository accounts) {
        this.accounts = accounts;
    }

    @Transactional(readOnly = true)
    public boolean isOwner(UUID accountId, Authentication authentication) {
        UUID caller = parse(authentication.getName());
        return caller != null && accounts.findOwnerAuthUserId(accountId).map(caller::equals).orElse(false);
    }

    private static UUID parse(String subject) {
        try {
            return UUID.fromString(subject);
        } catch (IllegalArgumentException e) {
            return null; // a service token's sub is its client id, never a user id
        }
    }
}
