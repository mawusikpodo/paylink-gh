package gh.paylink.auth.keys;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;

/**
 * Loads the RSA key that signs tokens. The key id ({@code kid}) is the key's RFC 7638 thumbprint,
 * so it stays the same across restarts and changes only when the key does.
 */
public final class SigningKey {

    static final int MIN_BITS = 2048;
    private static final String BEGIN = "-----BEGIN PRIVATE KEY-----";
    private static final String END = "-----END PRIVATE KEY-----";

    private SigningKey() {
    }

    public static RSAKey load(Path pem) {
        if (!Files.exists(pem)) {
            throw new IllegalStateException("Signing key " + pem.toAbsolutePath()
                    + " not found. Set PAYLINK_AUTH_SIGNING_KEY, or run deploy/scripts/dev-secrets.sh locally.");
        }
        if (!Files.isReadable(pem)) {
            // The image runs as a non-root user (ADR 006): a key mounted for another user is the usual cause.
            throw new IllegalStateException("Signing key " + pem.toAbsolutePath() + " exists but this process (user "
                    + System.getProperty("user.name") + ") cannot read it. Make it readable by the container's"
                    + " user or group 0, for example with a Kubernetes Secret's defaultMode and fsGroup.");
        }
        try {
            return fromPem(Files.readString(pem, StandardCharsets.US_ASCII));
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read signing key " + pem, e);
        }
    }

    static RSAKey fromPem(String pem) {
        int begin = pem.indexOf(BEGIN);
        int end = pem.indexOf(END);
        if (begin < 0 || end < begin) {
            throw new IllegalStateException(
                    "Signing key must be an unencrypted PKCS#8 PEM (\"" + BEGIN + "\"), e.g. from openssl genpkey");
        }
        byte[] der = Base64.getMimeDecoder().decode(pem.substring(begin + BEGIN.length(), end));
        try {
            KeyFactory rsa = KeyFactory.getInstance("RSA");
            if (!(rsa.generatePrivate(new PKCS8EncodedKeySpec(der)) instanceof RSAPrivateCrtKey privateKey)) {
                throw new IllegalStateException("Signing key must be an RSA private key with CRT parameters");
            }
            if (privateKey.getModulus().bitLength() < MIN_BITS) {
                throw new IllegalStateException("Signing key must be at least " + MIN_BITS + " bits");
            }
            RSAPublicKey publicKey = (RSAPublicKey) rsa.generatePublic(
                    new RSAPublicKeySpec(privateKey.getModulus(), privateKey.getPublicExponent()));
            RSAKey key = new RSAKey.Builder(publicKey)
                    .privateKey(privateKey)
                    .keyUse(KeyUse.SIGNATURE)
                    .algorithm(JWSAlgorithm.RS256)
                    .build();
            return new RSAKey.Builder(key).keyID(key.computeThumbprint().toString()).build();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Signing key is not a valid RSA PKCS#8 key", e);
        } catch (JOSEException e) {
            throw new IllegalStateException("Cannot compute the signing key's thumbprint", e);
        }
    }
}
