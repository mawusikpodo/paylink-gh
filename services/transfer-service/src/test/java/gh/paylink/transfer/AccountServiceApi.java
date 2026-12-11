package gh.paylink.transfer;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.web.client.RestClient;

/** Test helper that talks to the real account-service container, as a separate client would. */
public final class AccountServiceApi {

    public static final UUID FUNDING = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private final RestClient rest = RestClient.create(Containers.accountServiceUrl());

    record Created(UUID id) {
    }

    record Balance(BigDecimal availableBalance) {
    }

    public UUID newWallet() {
        String phone = "+2332" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
        return rest.post().uri("/accounts")
                .body(Map.of("fullName", "Test Customer", "phoneNumber", phone))
                .retrieve().body(Created.class).id();
    }

    public UUID newWallet(String amount) {
        UUID wallet = newWallet();
        rest.post().uri("/internal/postings")
                .body(Map.of("transferId", UUID.randomUUID(), "debitAccountId", FUNDING,
                        "creditAccountId", wallet, "amount", new BigDecimal(amount)))
                .retrieve().toBodilessEntity();
        return wallet;
    }

    public BigDecimal balance(UUID account) {
        return rest.get().uri("/accounts/{id}/balance", account).retrieve().body(Balance.class).availableBalance();
    }
}
