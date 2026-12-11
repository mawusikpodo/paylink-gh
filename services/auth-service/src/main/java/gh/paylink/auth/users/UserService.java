package gh.paylink.auth.users;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserService {

    /** BCrypt only reads the first 72 bytes; a longer password would silently lose its tail. */
    static final int MAX_PASSWORD_BYTES = 72;

    private static final Logger log = LoggerFactory.getLogger(UserService.class);

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;

    public UserService(UserRepository users, PasswordEncoder passwordEncoder) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
    }

    /** A customer login; the phone number is the username. */
    @Transactional
    public UserAccount createCustomer(String phoneNumber, String password) {
        return create(phoneNumber, password, Set.of(Role.CUSTOMER));
    }

    @Transactional
    public UserAccount create(String username, String password, Set<Role> roles) {
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            throw new PayLinkException(ErrorCode.VALIDATION_FAILED,
                    "Password must be at most " + MAX_PASSWORD_BYTES + " bytes in UTF-8");
        }
        try {
            UserAccount user = users.insert(username, passwordEncoder.encode(password), roles);
            // Ids only: usernames are phone numbers, which are personal data.
            log.info("User {} created with roles {}", user.id(), roles);
            return user;
        } catch (DuplicateKeyException e) {
            throw new PayLinkException(ErrorCode.USER_ALREADY_EXISTS, "A user with this username already exists");
        }
    }
}
