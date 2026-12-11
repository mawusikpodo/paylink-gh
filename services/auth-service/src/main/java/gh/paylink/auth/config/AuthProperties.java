package gh.paylink.auth.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * auth-service settings. Startup fails if any is missing, so a misconfigured server never issues
 * tokens.
 *
 * @param signingKey     path to the RSA private key (PKCS#8 PEM) that signs every token, absolute or
 *                       relative to the working directory
 * @param accessTokenTtl how long an access token lasts (ADR 003: 15 minutes)
 * @param clients        services that use the Client Credentials grant, by client id
 */
@Validated
@ConfigurationProperties("paylink.auth")
public record AuthProperties(
        @NotBlank String signingKey,
        @NotNull Duration accessTokenTtl,
        Map<String, @Valid ServiceClient> clients) {

    public AuthProperties {
        clients = clients == null ? Map.of() : Map.copyOf(clients);
    }

    /**
     * The key file as a filesystem path. Bound as a string on purpose: Spring's own String-to-Path
     * conversion goes through its resource loader and rejects relative paths such as {@code ../..}.
     */
    public Path signingKeyPath() {
        return Path.of(signingKey);
    }

    /**
     * @param secret at least 32 characters, from the environment only
     * @param scopes the only scopes this client may ask for
     */
    public record ServiceClient(
            @NotNull(message = "is not set; run deploy/scripts/dev-secrets.sh locally")
            @Size(min = 32, message = "must be at least 32 characters") String secret,
            @NotEmpty Set<String> scopes) {
    }
}
