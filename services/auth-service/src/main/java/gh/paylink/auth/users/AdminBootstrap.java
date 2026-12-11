package gh.paylink.auth.users;

import gh.paylink.auth.config.AuthProperties;
import gh.paylink.auth.config.AuthProperties.Admin;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

/**
 * Creates the first ADMIN when PAYLINK_ADMIN_USERNAME and PAYLINK_ADMIN_PASSWORD are set and that
 * user does not exist yet. An existing user is never changed, so a restart cannot reset a password.
 */
@Component
public class AdminBootstrap implements InitializingBean {

    static final int MIN_PASSWORD_LENGTH = 12;
    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9@._+-]{3,100}");
    private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);

    private final UserRepository users;
    private final UserService userService;
    private final Admin admin;

    public AdminBootstrap(UserRepository users, UserService userService, AuthProperties properties) {
        this.users = users;
        this.userService = userService;
        this.admin = properties.admin();
    }

    @Override
    public void afterPropertiesSet() {
        if (admin == null || admin.username() == null || admin.username().isBlank()) {
            return;
        }
        if (!USERNAME.matcher(admin.username()).matches()) {
            throw new IllegalStateException("PAYLINK_ADMIN_USERNAME must be 3 to 100 letters, digits or @._+-");
        }
        if (admin.password() == null || admin.password().length() < MIN_PASSWORD_LENGTH) {
            throw new IllegalStateException(
                    "PAYLINK_ADMIN_PASSWORD must be set and at least " + MIN_PASSWORD_LENGTH + " characters");
        }
        users.findByUsername(admin.username()).ifPresentOrElse(
                existing -> log.info("Admin user {} already exists; left unchanged", existing.id()),
                () -> userService.create(admin.username(), admin.password(), Set.of(Role.ADMIN)));
    }
}
