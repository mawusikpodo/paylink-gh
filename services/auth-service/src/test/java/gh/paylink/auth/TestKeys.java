package gh.paylink.auth;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/** Generates throwaway keys in PKCS#8 PEM, the format openssl genpkey writes. */
public final class TestKeys {

    private TestKeys() {
    }

    public static KeyPair generate(String algorithm, int bits) {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance(algorithm);
            generator.initialize(bits);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String pkcs8Pem(KeyPair pair) {
        String body = Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(pair.getPrivate().getEncoded());
        return "-----BEGIN PRIVATE KEY-----\n" + body + "\n-----END PRIVATE KEY-----\n";
    }

    /** A fresh RSA 2048 key in a temporary file. */
    public static Path rsaPemFile() {
        try {
            Path file = Files.createTempFile("auth-signing-key", ".pem");
            file.toFile().deleteOnExit();
            Files.writeString(file, pkcs8Pem(generate("RSA", 2048)));
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
