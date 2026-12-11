package gh.paylink.transfer.idempotency;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class IdempotentRequestTest {

    private static final UUID KEY = UUID.randomUUID();
    private static final UUID SOURCE = UUID.fromString("3f6c1a52-0000-4000-8000-000000000001");
    private static final UUID DESTINATION = UUID.fromString("b0e4d8c1-0000-4000-8000-000000000002");

    private static String hash(String amount, String narration) {
        return IdempotentRequest.walletTransfer("ama", KEY, SOURCE, DESTINATION, new BigDecimal(amount), narration)
                .requestHash();
    }

    @Test
    void theSameRequestHashesTheSameWhateverTheAmountsScale() {
        assertThat(hash("40", "Rent")).isEqualTo(hash("40.00", "Rent")).isEqualTo(hash("40.0", "Rent")).hasSize(64);
    }

    @Test
    void anyDifferenceChangesTheHash() {
        assertThat(hash("40", "Rent")).isNotEqualTo(hash("40.01", "Rent")).isNotEqualTo(hash("40", "Rent "))
                .isNotEqualTo(hash("40", null));
        assertThat(IdempotentRequest.walletTransfer("ama", KEY, DESTINATION, SOURCE, new BigDecimal("40"), "Rent")
                .requestHash()).isNotEqualTo(hash("40", "Rent"));
    }

    @Test
    void theHashIsOfCanonicalJson() {
        // Sorted keys, strings only: a stable value other implementations can reproduce.
        String json = "{\"amount\":\"40.00\",\"destination\":\"" + DESTINATION + "\",\"narration\":\"Rent\",\"source\":\""
                + SOURCE + "\",\"type\":\"WALLET\"}";
        assertThat(hash("40", "Rent")).isEqualTo(IdempotentRequest.sha256(json));
    }
}
