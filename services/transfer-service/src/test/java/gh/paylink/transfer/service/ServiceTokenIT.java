package gh.paylink.transfer.service;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.common.ErrorCode;
import gh.paylink.transfer.IntegrationTest;
import gh.paylink.transfer.domain.Transfer;
import gh.paylink.transfer.domain.TransferStatus;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * When auth-service refuses transfer-service's credentials, no posting is sent, so the transfer can
 * be failed outright: unlike a timeout, nothing can have moved.
 */
class ServiceTokenIT extends IntegrationTest {

    private static final String WRONG_SECRET = "not-the-real-secret-0123456789";

    /** Dynamic properties outrank the base class's inline one. */
    @DynamicPropertySource
    static void wrongSecret(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.client.registration.account-service.client-secret",
                () -> WRONG_SECRET);
    }

    @Autowired
    private TransferService transfers;

    @Autowired
    private ClientRegistrationRepository registrations;

    @Test
    void refusedCredentialsFailTheTransferAndMoveNothing() {
        assertThat(registrations.findByRegistrationId("account-service").getClientSecret())
                .as("the wrong secret is in effect").isEqualTo(WRONG_SECRET);
        UUID ama = accounts.newWallet("50.00");
        UUID kofi = accounts.newWallet();

        Transfer transfer = transfers.walletToWallet(ama, kofi, new BigDecimal("10.00"), null);

        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.FAILED);
        assertThat(transfer.getFailureReason()).isEqualTo(ErrorCode.SERVICE_UNAVAILABLE);
        assertThat(accounts.balance(ama)).isEqualByComparingTo("50.00");
        assertThat(accounts.balance(kofi)).isEqualByComparingTo("0.00");
    }
}
