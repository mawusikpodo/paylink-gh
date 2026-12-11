package gh.paylink.onboarding.documents;

import gh.paylink.onboarding.config.OnboardingProperties;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Files on local disk under {@code paylink.onboarding.documents.dir}, readable only by the service's
 * user. Development and tests only: a real deployment needs storage that survives the container.
 */
@Component
public class LocalDocumentStore implements DocumentStore {

    private static final Set<String> KINDS = Set.of("selfie");
    private static final Set<String> EXTENSIONS = Set.of("jpg", "png");
    private static final boolean POSIX = FileSystems.getDefault().supportedFileAttributeViews().contains("posix");

    private final Path root;

    public LocalDocumentStore(OnboardingProperties properties) {
        this.root = properties.documents().dir().toAbsolutePath().normalize();
    }

    @Override
    public String put(UUID signupId, String kind, String extension, byte[] content) {
        if (!KINDS.contains(kind) || !EXTENSIONS.contains(extension)) {
            throw new IllegalArgumentException("Unsupported document " + kind + "." + extension);
        }
        String key = signupId + "/" + kind + "-" + UUID.randomUUID() + "." + extension;
        Path file = resolve(key);
        try {
            createPrivateDirectories(file.getParent());
            Files.write(file, content, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            if (POSIX) {
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
            }
            return key;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not store a document for sign-up " + signupId, e);
        }
    }

    @Override
    public byte[] get(String key) {
        try {
            return Files.readAllBytes(resolve(key));
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read document " + key, e);
        }
    }

    /** A key never leaves the root, whatever it holds. */
    private Path resolve(String key) {
        Path file = root.resolve(key).normalize();
        if (!file.startsWith(root) || file.equals(root)) {
            throw new IllegalArgumentException("Invalid document key");
        }
        return file;
    }

    private void createPrivateDirectories(Path dir) throws IOException {
        if (POSIX) {
            Files.createDirectories(dir, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        } else {
            Files.createDirectories(dir);
        }
    }
}
