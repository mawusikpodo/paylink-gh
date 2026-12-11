package gh.paylink.auth.users;

import java.util.Set;
import java.util.UUID;

/**
 * A login. {@code id} becomes the token's {@code sub}; the username (a phone number for customers)
 * never leaves auth-service in a token.
 */
public record UserAccount(UUID id, String username, String passwordHash, boolean enabled, Set<Role> roles) {

    public UserAccount {
        roles = Set.copyOf(roles);
    }
}
