package gh.paylink.auth.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import gh.paylink.auth.TestKeys;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SigningKeyTest {

    @Test
    void loadsAPkcs8RsaKeyAndDerivesItsPublicHalf() throws Exception {
        KeyPair pair = TestKeys.generate("RSA", 2048);

        RSAKey key = SigningKey.fromPem(TestKeys.pkcs8Pem(pair));

        assertThat(key.isPrivate()).isTrue();
        assertThat(key.toRSAPublicKey()).isEqualTo(pair.getPublic());
        assertThat(key.getKeyUse()).isEqualTo(KeyUse.SIGNATURE);
        assertThat(key.getAlgorithm()).isEqualTo(JWSAlgorithm.RS256);
    }

    @Test
    void keyIdIsTheThumbprintSoItSurvivesRestarts() throws Exception {
        String pem = TestKeys.pkcs8Pem(TestKeys.generate("RSA", 2048));

        RSAKey first = SigningKey.fromPem(pem);
        RSAKey second = SigningKey.fromPem(pem);

        assertThat(first.getKeyID()).isEqualTo(second.getKeyID())
                .isEqualTo(first.computeThumbprint().toString());
        assertThat(SigningKey.fromPem(TestKeys.pkcs8Pem(TestKeys.generate("RSA", 2048))).getKeyID())
                .isNotEqualTo(first.getKeyID());
    }

    @Test
    void publishedFormHasNoPrivateParts() {
        RSAKey key = SigningKey.fromPem(TestKeys.pkcs8Pem(TestKeys.generate("RSA", 2048)));

        assertThat(key.toPublicJWK().isPrivate()).isFalse();
        assertThat(key.toPublicJWK().toJSONObject()).doesNotContainKeys("d", "p", "q", "dp", "dq", "qi");
    }

    @Test
    void refusesKeysShorterThan2048Bits() {
        String pem = TestKeys.pkcs8Pem(TestKeys.generate("RSA", 1024));

        assertThatThrownBy(() -> SigningKey.fromPem(pem)).hasMessageContaining("at least 2048 bits");
    }

    @Test
    void refusesNonRsaKeys() {
        String pem = TestKeys.pkcs8Pem(TestKeys.generate("EC", 256));

        assertThatThrownBy(() -> SigningKey.fromPem(pem)).hasMessageContaining("RSA");
    }

    @Test
    void refusesPkcs1AndOtherFormats() {
        assertThatThrownBy(() -> SigningKey.fromPem("-----BEGIN RSA PRIVATE KEY-----\nAAAA\n-----END RSA PRIVATE KEY-----"))
                .hasMessageContaining("PKCS#8");
    }

    @Test
    void aMissingFileSaysHowToCreateOne() {
        assertThatThrownBy(() -> SigningKey.load(Path.of("does/not/exist.pem")))
                .hasMessageContaining("PAYLINK_AUTH_SIGNING_KEY")
                .hasMessageContaining("dev-secrets.sh");
    }

    @Test
    void anUnreadableFileSaysItExistsAndWhoCannotReadIt(@TempDir Path dir) throws Exception {
        Path pem = Files.writeString(dir.resolve("key.pem"), "not read");
        Files.setPosixFilePermissions(pem, Set.of());
        assumeFalse(Files.isReadable(pem), "root reads any file, so this can't be shown as root");

        assertThatThrownBy(() -> SigningKey.load(pem))
                .hasMessageContaining("exists but this process")
                .hasMessageContaining(System.getProperty("user.name"))
                .hasMessageNotContaining("not found");
    }
}
