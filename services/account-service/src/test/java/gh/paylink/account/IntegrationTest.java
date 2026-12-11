package gh.paylink.account;

import gh.paylink.account.domain.Account;
import gh.paylink.account.domain.PostingType;
import gh.paylink.account.service.AccountService;
import gh.paylink.account.service.PostingCommand;
import gh.paylink.account.service.PostingService;
import gh.paylink.common.security.TestTokens;
import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * Base for integration tests. They share one Spring context and one Postgres container, so
 * each test creates its own wallets instead of cleaning tables.
 */
@SpringBootTest(properties = "server.address=127.0.0.1")
@Import({TestcontainersConfiguration.class, TestSecurityConfiguration.class})
public abstract class IntegrationTest {

    @Autowired
    protected AccountService accountService;

    @Autowired
    protected PostingService postingService;

    protected static String randomGhanaPhone() {
        return "+2332" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
    }

    protected static final TestTokens TOKENS = TestSecurityConfiguration.TOKENS;

    /** A wallet for a new customer whose login id is random; see {@link #newWallet(UUID)}. */
    protected UUID newWallet() {
        return newWallet(UUID.randomUUID());
    }

    /** A wallet owned by the customer whose tokens have {@code sub = owner}. */
    protected UUID newWallet(UUID owner) {
        return accountService.openWallet("Test Customer", randomGhanaPhone(), owner).account().getId();
    }

    protected UUID newWallet(String amount) {
        UUID wallet = newWallet();
        fund(wallet, amount);
        return wallet;
    }

    protected void fund(UUID wallet, String amount) {
        postingService.post(new PostingCommand(UUID.randomUUID(), PostingType.TRANSFER,
                Account.FUNDING_ACCOUNT_ID, wallet, new BigDecimal(amount)));
    }

    protected BigDecimal balance(UUID account) {
        return accountService.balance(account).getAvailableBalance();
    }
}
