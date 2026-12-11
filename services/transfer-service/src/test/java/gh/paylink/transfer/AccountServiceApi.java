package gh.paylink.transfer;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

/**
 * Test helper that talks to the real account-service container, as the other callers would:
 * onboarding-service opens wallets and transfer-service funds them, each with a real Client
 * Credentials token from auth-service; balances are read with an ADMIN token.
 */
public final class AccountServiceApi {

    public static final UUID FUNDING = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private final RestClient rest = RestClient.create(Containers.accountServiceUrl());
    private final String admin = Containers.TOKENS.admin(UUID.randomUUID());

    record Created(UUID id) {
    }

    record Balance(BigDecimal availableBalance) {
    }

    record Token(String access_token) {
    }

    /** A wallet whose owner nobody in the test signs in as. */
    public UUID newWallet() {
        return newWallet(UUID.randomUUID());
    }

    public UUID newWallet(String amount) {
        return newWallet(UUID.randomUUID(), amount);
    }

    /** A wallet owned by the customer whose tokens have {@code sub = owner}. */
    public UUID newWallet(UUID owner) {
        String phone = "+2332" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
        return rest.post().uri("/accounts")
                .headers(h -> h.setBearerAuth(serviceToken("onboarding-service",
                        Containers.ONBOARDING_SERVICE_SECRET, "accounts.write")))
                .body(Map.of("fullName", "Test Customer", "phoneNumber", phone, "authUserId", owner))
                .retrieve().body(Created.class).id();
    }

    public UUID newWallet(UUID owner, String amount) {
        UUID wallet = newWallet(owner);
        rest.post().uri("/internal/postings")
                .headers(h -> h.setBearerAuth(serviceToken("transfer-service",
                        Containers.TRANSFER_SERVICE_SECRET, "internal.postings")))
                .body(Map.of("transferId", UUID.randomUUID(), "debitAccountId", FUNDING,
                        "creditAccountId", wallet, "amount", new BigDecimal(amount)))
                .retrieve().toBodilessEntity();
        return wallet;
    }

    public BigDecimal balance(UUID account) {
        return rest.get().uri("/accounts/{id}/balance", account)
                .headers(h -> h.setBearerAuth(admin))
                .retrieve().body(Balance.class).availableBalance();
    }

    /** A fresh Client Credentials token from the real auth-service. */
    public static String serviceToken(String clientId, String secret, String scope) {
        LinkedMultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("scope", scope);
        return RestClient.create(Containers.authServiceUrl()).post().uri("/oauth2/token")
                .headers(h -> h.setBasicAuth(clientId, secret))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve().body(Token.class).access_token();
    }
}
