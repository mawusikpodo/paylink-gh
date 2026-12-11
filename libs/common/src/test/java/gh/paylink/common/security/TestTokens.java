package gh.paylink.common.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/**
 * Signs access tokens shaped like auth-service's (ADR 003) with a throwaway RSA key, for tests.
 * The key can be written out as a PKCS#8 PEM, so a real auth-service in a container signs with the
 * same key and both kinds of token are accepted by the same resource servers.
 */
public final class TestTokens {

    public static final String DEFAULT_ISSUER = "http://auth.paylink.test";

    private final String issuer;
    private final RSAKey key;
    private final NimbusJwtEncoder encoder;

    private TestTokens(String issuer, KeyPair pair) {
        this.issuer = issuer;
        try {
            RSAKey withoutId = new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                    .privateKey((RSAPrivateKey) pair.getPrivate())
                    .keyUse(KeyUse.SIGNATURE)
                    .algorithm(JWSAlgorithm.RS256)
                    .build();
            // The same key id auth-service derives: the RFC 7638 thumbprint.
            this.key = new RSAKey.Builder(withoutId).keyID(withoutId.computeThumbprint().toString()).build();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
        this.encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(key)));
    }

    public static TestTokens generate() {
        return generate(DEFAULT_ISSUER);
    }

    public static TestTokens generate(String issuer) {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return new TestTokens(issuer, generator.generateKeyPair());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public String issuer() {
        return issuer;
    }

    /** A customer's access token, as paylink-web would hold it. */
    public String customer(UUID userId) {
        return user(userId, "CUSTOMER");
    }

    public String admin(UUID userId) {
        return user(userId, "ADMIN");
    }

    public String user(UUID userId, String... roles) {
        return token(claims -> claims
                .subject(userId.toString())
                .audience(List.of("paylink-web"))
                .claim("scope", List.of("openid", "profile"))
                .claim(PayLinkAuthorities.ROLES_CLAIM, new ArrayList<>(Arrays.asList(roles))));
    }

    /** A service's Client Credentials token. */
    public String service(String clientId, String... scopes) {
        return token(claims -> claims
                .subject(clientId)
                .audience(List.of(clientId))
                .claim("scope", new ArrayList<>(Arrays.asList(scopes))));
    }

    /** A partner's Client Credentials token, as auth-service issues it (#31): role PARTNER, scope accounts.lookup. */
    public String partner(String clientId) {
        return token(claims -> claims
                .subject(clientId)
                .audience(List.of(clientId))
                .claim("scope", new ArrayList<>(List.of("accounts.lookup")))
                .claim(PayLinkAuthorities.ROLES_CLAIM, new ArrayList<>(List.of("PARTNER"))));
    }

    /** Any token: 15 minutes from this issuer, then {@code customize} changes what it needs. */
    public String token(Consumer<JwtClaimsSet.Builder> customize) {
        Instant now = Instant.now();
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .issuedAt(now)
                .notBefore(now)
                .expiresAt(now.plus(Duration.ofMinutes(15)))
                .id(UUID.randomUUID().toString());
        customize.accept(claims);
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(key.getKeyID()).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue();
    }

    public String expiredCustomer(UUID userId) {
        Instant past = Instant.now().minus(Duration.ofHours(1));
        return token(claims -> claims.subject(userId.toString())
                .issuedAt(past).notBefore(past).expiresAt(past.plus(Duration.ofMinutes(15)))
                .claim(PayLinkAuthorities.ROLES_CLAIM, List.of("CUSTOMER")));
    }

    /** What a resource server configured for this issuer and key would use. */
    public JwtDecoder decoder() {
        try {
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(key.toRSAPublicKey()).build();
            decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
            return decoder;
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The private key as a PKCS#8 PEM file, the format auth-service reads. */
    public Path writePrivateKeyPem() {
        try {
            String body = Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(key.toPrivateKey().getEncoded());
            Path file = Files.createTempFile("test-signing-key", ".pem");
            file.toFile().deleteOnExit();
            Files.writeString(file, "-----BEGIN PRIVATE KEY-----\n" + body + "\n-----END PRIVATE KEY-----\n");
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }
}
