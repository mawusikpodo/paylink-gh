package gh.paylink.common.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import gh.paylink.common.correlation.CorrelationId;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** The audit table and {@link AuditTrail} against real PostgreSQL 16 (#131). */
class AuditTableIT {

    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");
    private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");
    private static JdbcTemplate jdbc;
    private static TransactionTemplate transaction;
    private static AuditTrail audit;

    @BeforeAll
    static void start() throws IOException {
        POSTGRES.start();
        DriverManagerDataSource dataSource =
                new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
        transaction = new TransactionTemplate(transactions);
        audit = new AuditTrail(jdbc, transactions, Clock.fixed(NOW, ZoneOffset.UTC));
        jdbc.execute(canonicalSql());
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void aSuccessIsRecordedWithItsCorrelationId() {
        MDC.put(CorrelationId.MDC_KEY, "corr-131-a");

        audit.succeeded("admin@paylink.test", "KYC_APPROVE", "signup-a", "wallet w-1");

        assertThat(row("signup-a")).containsEntry("actor", "admin@paylink.test").containsEntry("action", "KYC_APPROVE")
                .containsEntry("outcome", "SUCCEEDED").containsEntry("correlation_id", "corr-131-a")
                .containsEntry("detail", "wallet w-1");
    }

    @Test
    void aSuccessCommitsOrRollsBackWithTheAction() {
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            audit.succeeded("admin", "KYC_APPROVE", "signup-b", null);
            throw new IllegalStateException("the action itself failed after the row was written");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(count("signup-b")).as("no success recorded for an action that rolled back").isZero();
    }

    @Test
    void aFailureIsKeptWhenTheActionRollsBack() {
        PayLinkException down = new PayLinkException(ErrorCode.SERVICE_UNAVAILABLE, "account-service is unavailable");

        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            audit.failed("admin", "KYC_APPROVE", "signup-c", down);
            throw down;
        })).isSameAs(down);

        assertThat(row("signup-c")).containsEntry("outcome", "FAILED")
                .containsEntry("detail", "SERVICE_UNAVAILABLE: account-service is unavailable");
    }

    @Test
    void rowsCannotBeChangedOrDeleted() {
        audit.succeeded("admin", "FAULTS_RESET", "signup-d", null);

        for (String sql : List.of("UPDATE audit_log SET actor = 'someone else' WHERE target = 'signup-d'",
                "DELETE FROM audit_log WHERE target = 'signup-d'", "TRUNCATE audit_log")) {
            // Spring files SQL state 42501 under "bad SQL grammar"; the trigger's own message is the cause's.
            assertThatThrownBy(() -> jdbc.execute(sql)).as(sql).isInstanceOf(DataAccessException.class)
                    .rootCause().hasMessageContaining("audit_log is append-only");
        }
        assertThat(row("signup-d")).containsEntry("actor", "admin");
    }

    @Test
    void longValuesAreCutNotRefused() {
        audit.succeeded("a".repeat(500), "FAULTS_CHANGE", "signup-e", "d".repeat(5000));

        Map<String, Object> row = row("signup-e");
        assertThat((String) row.get("actor")).hasSize(AuditTrail.MAX_ACTOR).endsWith("…");
        assertThat((String) row.get("detail")).hasSize(AuditTrail.MAX_DETAIL);
    }

    @Test
    void theActorComesFromTheSecurityContext() {
        var context = org.springframework.security.core.context.SecurityContextHolder.getContext();
        try {
            assertThat(AuditTrail.currentActor()).isEqualTo(AuditTrail.UNAUTHENTICATED);
            context.setAuthentication(new org.springframework.security.authentication.TestingAuthenticationToken(
                    "admin@paylink.test", null, "ROLE_ADMIN"));
            assertThat(AuditTrail.currentActor()).isEqualTo("admin@paylink.test");
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    void otherFailuresAreDescribedByTypeAndMessage() {
        assertThat(AuditTrail.describe(new IllegalArgumentException("rate must be at most 1")))
                .isEqualTo("IllegalArgumentException: rate must be at most 1");
        assertThat(AuditTrail.describe(new NullPointerException())).isEqualTo("NullPointerException");
    }

    /** Every service's audit_log migration is the canonical SQL, byte for byte. */
    @Test
    void everyServiceCreatesTheSameTable() throws IOException {
        Path root = repositoryRoot();
        List<Path> copies;
        try (Stream<Path> files = Files.walk(root)) {
            copies = files.filter(f -> f.toString().contains("/src/main/resources/db/migration/"))
                    .filter(f -> f.getFileName().toString().endsWith("__audit_log.sql")).sorted().toList();
        }
        assertThat(copies).extracting(f -> root.relativize(f).getName(1).toString())
                .containsExactlyInAnyOrder("account-service", "onboarding-service", "momo-simulator", "ghipss-simulator");
        for (Path copy : copies) {
            assertThat(Files.readString(copy, StandardCharsets.UTF_8)).as(copy.toString()).isEqualTo(canonicalSql());
        }
    }

    private static Map<String, Object> row(String target) {
        return jdbc.queryForMap("SELECT * FROM audit_log WHERE target = ?", target);
    }

    private static int count(String target) {
        return Objects.requireNonNull(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE target = ?", Integer.class, target));
    }

    private static String canonicalSql() throws IOException {
        try (var in = AuditTrail.class.getResourceAsStream("audit_log.sql")) {
            return new String(Objects.requireNonNull(in, "audit_log.sql").readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static Path repositoryRoot() {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            if (Files.isDirectory(dir.resolve("libs/common")) && Files.isDirectory(dir.resolve("services"))) {
                return dir;
            }
        }
        throw new IllegalStateException("Not inside the PayLink repository");
    }
}
