package gh.paylink.auth.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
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
 * @param accessTokenTtl  how long an access token lasts (ADR 003: 15 minutes)
 * @param refreshTokenTtl how long a login lasts: refresh tokens rotate, but never past this from login
 * @param clients         services that use the Client Credentials grant, by client id
 * @param webClient       the web app, a public client using Authorization Code with PKCE
 * @param admin           the first admin, created at startup when set
 */
@Validated
@ConfigurationProperties("paylink.auth")
public record AuthProperties(
        @NotBlank String signingKey,
        @NotNull Duration accessTokenTtl,
        @NotNull Duration refreshTokenTtl,
        Map<String, @Valid ServiceClient> clients,
        Map<String, @Valid PartnerClient> partners,
        @NotNull @Valid WebClient webClient,
        Admin admin) {

    /** The only scopes a partner may be given (#31): a partner never gets an internal scope by mistake. */
    public static final Set<String> PARTNER_SCOPES = Set.of("accounts.lookup");

    public AuthProperties {
        clients = clients == null ? Map.of() : Map.copyOf(clients);
        partners = partners == null ? Map.of() : Map.copyOf(partners);
        for (Map.Entry<String, PartnerClient> partner : partners.entrySet()) {
            Set<String> extra = new java.util.TreeSet<>(partner.getValue().scopes() == null ? Set.of() : partner.getValue().scopes());
            extra.removeAll(PARTNER_SCOPES);
            if (!extra.isEmpty()) {
                throw new IllegalArgumentException("Partner " + partner.getKey() + " asks for scopes " + extra
                        + "; partners may only have " + new java.util.TreeSet<>(PARTNER_SCOPES));
            }
            if (clients.containsKey(partner.getKey())) {
                throw new IllegalArgumentException("Partner " + partner.getKey() + " has the id of a service client");
            }
        }
    }

    /**
     * The key file as a filesystem path. Bound as a string on purpose: Spring's own String-to-Path
     * conversion goes through its resource loader and rejects relative paths such as {@code ../..}.
     */
    public Path signingKeyPath() {
        return Path.of(signingKey);
    }

    /**
     * @param clientId               {@code paylink-web}
     * @param redirectUris           exact URIs the browser may be sent back to with a code
     * @param postLogoutRedirectUris exact URIs the browser may be sent to after logout
     * @param allowedOrigin          the web app's origin, allowed to call the token endpoints (CORS)
     */
    public record WebClient(
            @NotBlank String clientId,
            @NotEmpty List<URI> redirectUris,
            List<URI> postLogoutRedirectUris,
            @NotBlank String allowedOrigin) {

        public WebClient {
            postLogoutRedirectUris = postLogoutRedirectUris == null ? List.of() : List.copyOf(postLogoutRedirectUris);
        }
    }

    /** Both from the environment only; either may be blank, and then no admin is created. */
    public record Admin(String username, String password) {
    }

    /**
     * A partner's Client Credentials client: its tokens carry {@code roles: [PARTNER]}.
     *
     * @param secret at least 32 characters, from the environment only; blank means the partner is not registered
     * @param scopes from {@link #PARTNER_SCOPES} only
     */
    public record PartnerClient(
            @Pattern(regexp = "(.{32,})?", message = "must be at least 32 characters, or blank to leave the partner out")
            String secret,
            @NotEmpty Set<String> scopes) {

        public boolean enabled() {
            return secret != null && !secret.isBlank();
        }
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
