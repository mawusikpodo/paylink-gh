package gh.paylink.transfer.idempotency;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** The {@code idempotency_key} table. */
@Repository
public class IdempotencyKeys {

    private final JdbcClient jdbc;
    private final IdempotencyProperties properties;
    private final Clock clock;

    public IdempotencyKeys(JdbcClient jdbc, IdempotencyProperties properties, Clock clock) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * The transfer an unexpired key already names, if any.
     *
     * @throws PayLinkException IDEMPOTENCY_KEY_REUSED when the key was used for a different request
     */
    public Optional<UUID> transferFor(IdempotentRequest request) {
        return jdbc.sql("""
                        SELECT request_hash, transfer_id FROM idempotency_key
                        WHERE caller = ? AND key = ? AND expires_at > ?""")
                .params(request.caller(), request.key(), Timestamp.from(clock.instant()))
                .query((rs, row) -> {
                    if (!rs.getString("request_hash").equals(request.requestHash())) {
                        throw new PayLinkException(ErrorCode.IDEMPOTENCY_KEY_REUSED,
                                "Idempotency-Key " + request.key() + " was already used for a different transfer");
                    }
                    return rs.getObject("transfer_id", UUID.class);
                })
                .optional();
    }

    /**
     * Records the key for {@code transferId}, in the caller's transaction (the one inserting the
     * transfer). Waits at most {@code lockTimeout} for a concurrent request holding the same key.
     *
     * @return false when the key is already taken (the caller must roll back)
     * @throws org.springframework.dao.DataAccessException with SQL state 55P03 when the wait times out
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean claim(IdempotentRequest request, UUID transferId) {
        jdbc.sql("SELECT set_config('lock_timeout', ?, true)")
                .param(properties.lockTimeout().toMillis() + "ms")
                .query(String.class).single();
        Instant now = clock.instant();
        // An expired key not yet cleaned up frees its slot.
        jdbc.sql("DELETE FROM idempotency_key WHERE caller = ? AND key = ? AND expires_at <= ?")
                .params(request.caller(), request.key(), Timestamp.from(now))
                .update();
        return jdbc.sql("""
                        INSERT INTO idempotency_key (caller, key, request_hash, transfer_id, created_at, expires_at)
                        VALUES (?, ?, ?, ?, ?, ?)
                        ON CONFLICT (caller, key) DO NOTHING""")
                .params(request.caller(), request.key(), request.requestHash(), transferId,
                        Timestamp.from(now), Timestamp.from(now.plus(properties.ttl())))
                .update() == 1;
    }

    /** Deletes expired keys; returns how many. */
    public int removeExpired() {
        return jdbc.sql("DELETE FROM idempotency_key WHERE expires_at <= ?")
                .param(Timestamp.from(clock.instant()))
                .update();
    }
}
