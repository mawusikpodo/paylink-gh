package gh.paylink.simulator.momo.payment;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class TransactionStore {

    private static final RowMapper<Transaction> ROW = TransactionStore::map;

    private final JdbcClient jdbc;

    public TransactionStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Stores {@code candidate} unless its client already used the reference for this kind, and returns
     * what is stored: the candidate, or the first transaction with that reference. Two requests racing
     * with one reference both get the same row: the second insert waits for the first and does nothing.
     */
    public Transaction insertOrGet(Transaction candidate) {
        int inserted = jdbc.sql("""
                        INSERT INTO momo_transaction (id, client_id, kind, reference, msisdn, amount, currency, note,
                                                      status, created_at, settle_at, callback_status)
                        VALUES (:id, :client, :kind, :reference, :msisdn, :amount, :currency, :note,
                                'PENDING', :createdAt, :settleAt, 'NOT_DUE')
                        ON CONFLICT (client_id, kind, reference) DO NOTHING""")
                .param("id", candidate.id())
                .param("client", candidate.clientId())
                .param("kind", candidate.kind().name())
                .param("reference", candidate.reference())
                .param("msisdn", candidate.msisdn())
                .param("amount", candidate.amount())
                .param("currency", candidate.currency())
                .param("note", candidate.note())
                .param("createdAt", Timestamp.from(candidate.createdAt()))
                .param("settleAt", Timestamp.from(candidate.settleAt()))
                .update();
        return inserted == 1 ? candidate
                : find(candidate.clientId(), candidate.kind(), candidate.reference()).orElseThrow();
    }

    public Optional<Transaction> find(String clientId, Kind kind, String reference) {
        return jdbc.sql("SELECT * FROM momo_transaction WHERE client_id = ? AND kind = ? AND reference = ?")
                .params(clientId, kind.name(), reference)
                .query(ROW)
                .optional();
    }

    /** PENDING transactions due to settle, locked so that one job instance settles each. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public List<Transaction> lockDueForSettlement(Instant now, int limit) {
        return jdbc.sql("""
                        SELECT * FROM momo_transaction
                        WHERE status = 'PENDING' AND settle_at <= ?
                        ORDER BY settle_at
                        LIMIT ?
                        FOR UPDATE SKIP LOCKED""")
                .params(Timestamp.from(now), limit)
                .query(ROW)
                .list();
    }

    /** A lost callback is recorded as ABANDONED at once, so it is never sent. */
    public void settle(UUID id, Status status, String reason, Instant settledAt, boolean duplicateCallback,
                       boolean lostCallback) {
        jdbc.sql("""
                        UPDATE momo_transaction
                        SET status = ?, reason = ?, settled_at = ?, duplicate_callback = ?,
                            callback_status = ?, next_callback_at = ?
                        WHERE id = ? AND status = 'PENDING'""")
                .params(status.name(), reason, Timestamp.from(settledAt), duplicateCallback,
                        lostCallback ? "ABANDONED" : "DUE", lostCallback ? null : Timestamp.from(settledAt), id)
                .update();
    }

    /**
     * Callbacks due now, leased until {@code leaseUntil} in one statement so that no other job instance
     * sends them meanwhile. The caller sends them without holding a database transaction open.
     */
    public List<Transaction> leaseDueCallbacks(Instant now, Instant leaseUntil, int limit) {
        return jdbc.sql("""
                        UPDATE momo_transaction SET next_callback_at = ?
                        WHERE id IN (SELECT id FROM momo_transaction
                                     WHERE callback_status = 'DUE' AND next_callback_at <= ?
                                     ORDER BY next_callback_at
                                     LIMIT ?
                                     FOR UPDATE SKIP LOCKED)
                        RETURNING *""")
                .params(Timestamp.from(leaseUntil), Timestamp.from(now), limit)
                .query(ROW)
                .list();
    }

    public void callbackDelivered(UUID id, int sent) {
        jdbc.sql("""
                        UPDATE momo_transaction
                        SET callback_status = 'DELIVERED', callback_attempts = callback_attempts + 1,
                            callbacks_sent = callbacks_sent + ?, next_callback_at = NULL
                        WHERE id = ?""")
                .params(sent, id)
                .update();
    }

    public void callbackFailed(UUID id, Instant retryAt) {
        jdbc.sql("""
                        UPDATE momo_transaction
                        SET callback_attempts = callback_attempts + 1, next_callback_at = ?
                        WHERE id = ?""")
                .params(Timestamp.from(retryAt), id)
                .update();
    }

    public void callbackAbandoned(UUID id) {
        jdbc.sql("""
                        UPDATE momo_transaction
                        SET callback_status = 'ABANDONED', callback_attempts = callback_attempts + 1,
                            next_callback_at = NULL
                        WHERE id = ?""")
                .param(id)
                .update();
    }

    private static Transaction map(ResultSet rs, int row) throws SQLException {
        return new Transaction(
                rs.getObject("id", UUID.class),
                rs.getString("client_id"),
                Kind.valueOf(rs.getString("kind")),
                rs.getString("reference"),
                rs.getString("msisdn"),
                rs.getBigDecimal("amount"),
                rs.getString("currency"),
                rs.getString("note"),
                Status.valueOf(rs.getString("status")),
                rs.getString("reason"),
                instant(rs, "created_at"),
                instant(rs, "settle_at"),
                instant(rs, "settled_at"),
                CallbackStatus.valueOf(rs.getString("callback_status")),
                rs.getInt("callback_attempts"),
                instant(rs, "next_callback_at"),
                rs.getBoolean("duplicate_callback"),
                rs.getInt("callbacks_sent"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
