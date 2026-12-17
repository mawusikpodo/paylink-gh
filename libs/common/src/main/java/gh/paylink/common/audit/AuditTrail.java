package gh.paylink.common.audit;

import gh.paylink.common.PayLinkException;
import gh.paylink.common.correlation.CorrelationId;
import java.sql.Timestamp;
import java.time.Clock;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.ClassUtils;

/**
 * Records privileged actions in the service's own {@code audit_log} table (#131,
 * docs/design/audit-log.md): who, what, on what, when, with which correlation id, and how it ended.
 * <p>
 * A success is written in the caller's transaction, so the action and its row commit together. A
 * failure is written in a new transaction, so the attempt stays on record after the action's own
 * transaction has rolled back. The table refuses updates and deletes (a trigger, see
 * {@code audit_log.sql}).
 */
public class AuditTrail {

    public static final String UNAUTHENTICATED = "unauthenticated";
    private static final boolean SECURITY_PRESENT = ClassUtils.isPresent(
            "org.springframework.security.core.context.SecurityContextHolder", AuditTrail.class.getClassLoader());
    static final int MAX_ACTOR = 200;
    static final int MAX_TARGET = 200;
    static final int MAX_DETAIL = 1000;
    private static final String INSERT = """
            INSERT INTO audit_log (occurred_at, actor, action, target, outcome, correlation_id, detail)
            VALUES (?, ?, ?, ?, ?, ?, ?)""";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate newTransaction;
    private final Clock clock;

    public AuditTrail(JdbcTemplate jdbc, PlatformTransactionManager transactions, Clock clock) {
        this.jdbc = jdbc;
        this.newTransaction = new TransactionTemplate(transactions);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
    }

    /** The action succeeded: recorded in the caller's transaction, if there is one. */
    public void succeeded(String actor, String action, String target, @Nullable String detail) {
        insert(actor, action, target, AuditOutcome.SUCCEEDED, detail);
    }

    /** The action failed: recorded in a transaction of its own, whatever happens to the caller's. */
    public void failed(String actor, String action, String target, Throwable cause) {
        newTransaction.executeWithoutResult(status -> insert(actor, action, target, AuditOutcome.FAILED, describe(cause)));
    }

    /**
     * Who is making the current request: an ADMIN's username, or a client's id (client credentials),
     * from the security context; {@code unauthenticated} when there is none.
     */
    public static String currentActor() {
        if (!SECURITY_PRESENT) {
            return UNAUTHENTICATED;
        }
        var authentication = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return authentication == null || !authentication.isAuthenticated() ? UNAUTHENTICATED : authentication.getName();
    }

    /** A business error as its code and the detail clients see; anything else as its type and message. */
    static String describe(Throwable cause) {
        if (cause instanceof PayLinkException e) {
            return e.code().name() + ": " + e.getMessage();
        }
        return cause.getClass().getSimpleName() + (cause.getMessage() == null ? "" : ": " + cause.getMessage());
    }

    private void insert(String actor, String action, String target, AuditOutcome outcome, @Nullable String detail) {
        jdbc.update(INSERT, Timestamp.from(clock.instant()), cut(actor, MAX_ACTOR), action, cut(target, MAX_TARGET),
                outcome.name(), CorrelationId.current().orElse(null), detail == null ? null : cut(detail, MAX_DETAIL));
    }

    private static String cut(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max - 1) + "…";
    }
}
