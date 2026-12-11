package gh.paylink.simulator.ghipss.transfer;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class TransferStore {

    private final JdbcClient jdbc;

    public TransferStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Stores {@code candidate} unless its client already used the reference, and returns what is
     * stored. Two requests racing with one reference both get the same row.
     */
    public BankTransfer insertOrGet(BankTransfer candidate) {
        int inserted = jdbc.sql("""
                        INSERT INTO bank_transfer (id, client_id, reference, bank_code, account_number, amount,
                                                   currency, narration, status, created_at, settle_at)
                        VALUES (:id, :client, :reference, :bank, :account, :amount, :currency, :narration,
                                'PROCESSING', :createdAt, :settleAt)
                        ON CONFLICT (client_id, reference) DO NOTHING""")
                .param("id", candidate.id())
                .param("client", candidate.clientId())
                .param("reference", candidate.reference())
                .param("bank", candidate.bankCode())
                .param("account", candidate.accountNumber())
                .param("amount", candidate.amount())
                .param("currency", candidate.currency())
                .param("narration", candidate.narration())
                .param("createdAt", Timestamp.from(candidate.createdAt()))
                .param("settleAt", Timestamp.from(candidate.settleAt()))
                .update();
        return inserted == 1 ? candidate : find(candidate.clientId(), candidate.reference()).orElseThrow();
    }

    public Optional<BankTransfer> find(String clientId, String reference) {
        return jdbc.sql("SELECT * FROM bank_transfer WHERE client_id = ? AND reference = ?")
                .params(clientId, reference)
                .query(TransferStore::map)
                .optional();
    }

    /** PROCESSING transfers due to settle, locked so that one job instance settles each. */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<BankTransfer> lockDueForSettlement(Instant now, int limit) {
        return jdbc.sql("""
                        SELECT * FROM bank_transfer
                        WHERE status = 'PROCESSING' AND settle_at <= ?
                        ORDER BY settle_at
                        LIMIT ?
                        FOR UPDATE SKIP LOCKED""")
                .params(Timestamp.from(now), limit)
                .query(TransferStore::map)
                .list();
    }

    public void settle(UUID id, TransferStatus status, String reason, Instant settledAt) {
        jdbc.sql("UPDATE bank_transfer SET status = ?, reason = ?, settled_at = ? WHERE id = ? AND status = 'PROCESSING'")
                .params(status.name(), reason, Timestamp.from(settledAt), id)
                .update();
    }

    private static BankTransfer map(ResultSet rs, int row) throws SQLException {
        Timestamp settled = rs.getTimestamp("settled_at");
        return new BankTransfer(
                rs.getObject("id", UUID.class),
                rs.getString("client_id"),
                rs.getString("reference"),
                rs.getString("bank_code"),
                rs.getString("account_number"),
                rs.getBigDecimal("amount"),
                rs.getString("currency"),
                rs.getString("narration"),
                TransferStatus.valueOf(rs.getString("status")),
                rs.getString("reason"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("settle_at").toInstant(),
                settled == null ? null : settled.toInstant());
    }
}
