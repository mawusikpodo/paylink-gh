package gh.paylink.onboarding.documents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gh.paylink.onboarding.config.OnboardingProperties;
import java.net.URI;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalDocumentStoreTest {

    @TempDir
    Path root;

    private LocalDocumentStore store() {
        return new LocalDocumentStore(new OnboardingProperties(
                new OnboardingProperties.Otp("00".repeat(32), Duration.ofMinutes(5), 5, Duration.ofMinutes(1), 5),
                new OnboardingProperties.AuthService(URI.create("http://localhost:9000")),
                new OnboardingProperties.AccountService(URI.create("http://localhost:8081")),
                new OnboardingProperties.Documents(root)));
    }

    @Test
    void aStoredFileReadsBackUnderItsSignup() {
        UUID signup = UUID.randomUUID();
        String key = store().put(signup, "selfie", "jpg", new byte[] {1, 2, 3});

        assertThat(key).startsWith(signup + "/selfie-").endsWith(".jpg");
        assertThat(store().get(key)).containsExactly(1, 2, 3);
    }

    @Test
    void filesAreReadableOnlyByTheService() throws Exception {
        String key = store().put(UUID.randomUUID(), "selfie", "png", new byte[] {1});
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(root.resolve(key)))).isEqualTo("rw-------");
            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(root.resolve(key).getParent())))
                    .isEqualTo("rwx------");
        }
    }

    @Test
    void keysCannotLeaveTheRoot() {
        assertThatThrownBy(() -> store().get("../../etc/passwd")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store().get("/etc/passwd")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void onlyKnownKindsAndImageTypesAreStored() {
        assertThatThrownBy(() -> store().put(UUID.randomUUID(), "../x", "jpg", new byte[0]))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store().put(UUID.randomUUID(), "selfie", "html", new byte[0]))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
