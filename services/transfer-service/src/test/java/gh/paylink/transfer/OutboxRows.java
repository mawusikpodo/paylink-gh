package gh.paylink.transfer;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The statuses a transfer's outbox rows carry, oldest first (#56). */
public final class OutboxRows {

    private OutboxRows() {
    }

    public static List<String> statuses(JdbcClient jdbc, String transferId) {
        return jdbc.sql("SELECT payload->>'status' FROM outbox WHERE aggregate_id = :id ORDER BY id")
                .param("id", UUID.fromString(transferId)).query(String.class).list();
    }
}
