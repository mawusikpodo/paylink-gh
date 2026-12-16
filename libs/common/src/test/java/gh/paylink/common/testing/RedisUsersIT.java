package gh.paylink.common.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.Container;

/**
 * The cluster's Redis users (#147, {@code deploy/redis/users.acl.template}): each service reaches
 * its own keys and nothing else, and no one without a password gets past PING.
 */
class RedisUsersIT {

    private static final RedisWithUsers REDIS = new RedisWithUsers();

    @BeforeAll
    static void start() {
        REDIS.start();
    }

    @AfterAll
    static void stop() {
        REDIS.stop();
    }

    @Test
    void withoutAPasswordOnlyPingWorks() {
        assertThat(cli(null, "PING")).isEqualTo("PONG");
        assertThat(cli(null, "GET", "paylink:auth:session:sessions:x")).contains("NOPERM");
        assertThat(cli(null, "SET", "anything", "1")).contains("NOPERM");
    }

    @Test
    void theGatewayHasItsBucketsAndNothingElse() {
        assertThat(cli("gateway", "EVAL", "return redis.call('SET', KEYS[1], 'v')", "1",
                "paylink:rate:transfers:someone")).isEqualTo("OK");
        assertThat(cli("gateway", "SET", "paylink:quota:partner:demo", "v")).isEqualTo("OK");
        assertThat(cli("gateway", "GET", "paylink:auth:session:sessions:x")).contains("NOPERM");
        assertThat(cli("gateway", "FLUSHALL")).contains("NOPERM");
        assertThat(cli("gateway", "KEYS", "*")).contains("NOPERM");
        assertThat(cli("gateway", "CONFIG", "GET", "maxmemory")).contains("NOPERM");
    }

    @Test
    void authServiceHasItsSessionsAndNothingElse() {
        String session = "paylink:auth:session:sessions:a";
        assertThat(cli("auth-service", "HSET", session, "creationTime", "1")).isEqualTo("1");
        assertThat(cli("auth-service", "PEXPIRE", session, "900000")).isEqualTo("1");
        assertThat(cli("auth-service", "RENAME", session, "paylink:auth:session:sessions:b")).isEqualTo("OK");
        assertThat(cli("auth-service", "DEL", "paylink:auth:session:sessions:b")).isEqualTo("1");
        assertThat(cli("auth-service", "GET", "paylink:rate:transfers:someone")).contains("NOPERM");
        assertThat(cli("auth-service", "EVAL", "return 1", "0")).contains("NOPERM");
        assertThat(cli("auth-service", "FLUSHDB")).contains("NOPERM");
    }

    @Test
    void aWrongPasswordIsRefused() {
        assertThat(cliAs("auth-service", "wrong-password", "GET", "paylink:auth:session:sessions:a"))
                .contains("WRONGPASS");
    }

    private static String cli(String user, String... command) {
        return cliAs(user, user == null ? null : RedisWithUsers.password(user), command);
    }

    private static String cliAs(String user, String password, String... command) {
        List<String> args = new ArrayList<>(List.of("redis-cli"));
        if (user != null) {
            args.addAll(List.of("--user", user, "--pass", password, "--no-auth-warning"));
        }
        args.addAll(List.of(command));
        try {
            Container.ExecResult result = REDIS.execInContainer(args.toArray(String[]::new));
            return (result.getStdout() + result.getStderr()).strip();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
