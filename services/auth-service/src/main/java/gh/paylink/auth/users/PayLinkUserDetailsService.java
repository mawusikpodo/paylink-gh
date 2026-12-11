package gh.paylink.auth.users;

import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

/**
 * Feeds the login form. Returns Spring's own {@link User}, which the authorization store already
 * knows how to save and read back as JSON.
 */
@Service
public class PayLinkUserDetailsService implements UserDetailsService {

    private final UserRepository users;

    public PayLinkUserDetailsService(UserRepository users) {
        this.users = users;
    }

    @Override
    public UserDetails loadUserByUsername(String username) {
        UserAccount user = users.findByUsername(username)
                .orElseThrow(() -> new UsernameNotFoundException("Unknown user"));
        return User.withUsername(user.username())
                .password(user.passwordHash())
                .disabled(!user.enabled())
                .roles(user.roles().stream().map(Role::name).toArray(String[]::new))
                .build();
    }
}
