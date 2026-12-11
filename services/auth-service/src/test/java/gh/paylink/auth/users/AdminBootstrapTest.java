package gh.paylink.auth.users;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import gh.paylink.auth.config.AuthProperties;
import gh.paylink.auth.config.AuthProperties.Admin;
import gh.paylink.auth.config.AuthProperties.WebClient;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AdminBootstrapTest {

    private final UserRepository users = mock(UserRepository.class);
    private final UserService userService = mock(UserService.class);

    @Test
    void createsTheAdminWhenMissing() {
        when(users.findByUsername("ops@paylink.test")).thenReturn(Optional.empty());

        bootstrap(new Admin("ops@paylink.test", "a-long-password")).afterPropertiesSet();

        verify(userService).create("ops@paylink.test", "a-long-password", Set.of(Role.ADMIN));
    }

    @Test
    void neverChangesAnExistingAdmin() {
        when(users.findByUsername("ops@paylink.test")).thenReturn(Optional.of(
                new UserAccount(UUID.randomUUID(), "ops@paylink.test", "{bcrypt}x", true, Set.of(Role.ADMIN))));

        bootstrap(new Admin("ops@paylink.test", "a-different-password")).afterPropertiesSet();

        verify(userService, never()).create(any(), any(), any());
    }

    @Test
    void doesNothingWhenNoAdminIsConfigured() {
        bootstrap(new Admin("", "")).afterPropertiesSet();
        bootstrap(null).afterPropertiesSet();

        verify(userService, never()).create(any(), any(), any());
    }

    @Test
    void refusesAShortPassword() {
        assertThatThrownBy(() -> bootstrap(new Admin("ops@paylink.test", "short")).afterPropertiesSet())
                .hasMessageContaining("at least 12 characters");
    }

    @Test
    void refusesAnOddUsername() {
        assertThatThrownBy(() -> bootstrap(new Admin("ops\n<script>", "a-long-password")).afterPropertiesSet())
                .hasMessageContaining("PAYLINK_ADMIN_USERNAME");
    }

    private AdminBootstrap bootstrap(Admin admin) {
        AuthProperties properties = new AuthProperties("key.pem", Duration.ofMinutes(15), Duration.ofHours(8), Map.of(), Map.of(),
                new WebClient("paylink-web", List.of(URI.create("http://localhost:5173/callback")), List.of(),
                        "http://localhost:5173"),
                admin);
        return new AdminBootstrap(users, userService, properties);
    }
}
