package gh.paylink.common.testing;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.images.builder.Transferable;

/**
 * Redis 7.4 with the users the cluster's Redis has (#147): rendered from
 * {@code deploy/redis/users.acl.template}, as {@code deploy/redis/render-acl.sh} does, so tests run
 * against the same rules. Each user's password is {@link #password(String)}.
 */
public final class RedisWithUsers extends GenericContainer<RedisWithUsers> {

    static final String TEMPLATE = "deploy/redis/users.acl.template";
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{([a-z-]+)}}");

    public RedisWithUsers() {
        super("redis:7.4-alpine");
        withExposedPorts(6379);
        withCopyToContainer(Transferable.of(acl(), 0644), "/etc/redis/users.acl");
        withCommand("redis-server", "--aclfile", "/etc/redis/users.acl");
    }

    /** The test password of a Redis user, e.g. {@code gateway}. */
    public static String password(String user) {
        return user + "-test-password";
    }

    public int port() {
        return getMappedPort(6379);
    }

    static String acl() {
        return template().lines()
                .filter(line -> line.startsWith("user "))
                .map(RedisWithUsers::withHashes)
                .collect(Collectors.joining("\n", "", "\n"));
    }

    private static String withHashes(String line) {
        Matcher placeholder = PLACEHOLDER.matcher(line);
        return placeholder.replaceAll(match -> sha256(password(match.group(1))));
    }

    /** The template, found from the module's directory or the repository's root. */
    private static String template() {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path file = dir.resolve(TEMPLATE);
            if (Files.isRegularFile(file)) {
                try {
                    return Files.readString(file);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        }
        throw new IllegalStateException("No " + TEMPLATE + " above " + Path.of("").toAbsolutePath());
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
