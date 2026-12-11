package gh.paylink.account.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gh.paylink.account.TestcontainersConfiguration;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

/**
 * JPA slice against real PostgreSQL 16 with the Flyway schema: the repository queries and the
 * database constraints that back up the service rules. Each test rolls back.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestcontainersConfiguration.class)
class RepositoryIT {

    @Autowired
    private CustomerRepository customers;

    @Autowired
    private AccountRepository accounts;

    @Autowired
    private LedgerEntryRepository entries;

    @Autowired
    private EntityManager em;

    @Test
    void walletRoundTripsWithGhsAndZeroBalance() {
        Customer ama = customers.save(new Customer("Ama Mensah", "+233241000001", UUID.randomUUID()));
        Account wallet = accounts.saveAndFlush(Account.openWallet(ama.getId()));
        em.clear();

        Account loaded = accounts.findById(wallet.getId()).orElseThrow();
        assertThat(loaded.getCurrency()).isEqualTo("GHS");
        assertThat(loaded.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(loaded.getAvailableBalance()).isEqualByComparingTo("0.00");
        assertThat(loaded.getCustomerId()).isEqualTo(ama.getId());
    }

    @Test
    void seededFundingAccountExists() {
        assertThat(accounts.findById(Account.FUNDING_ACCOUNT_ID)).get()
                .extracting(Account::getType, Account::getName)
                .containsExactly(AccountType.SYSTEM, "FUNDING");
    }

    @Test
    void phoneNumberLookupAndUniqueness() {
        customers.saveAndFlush(new Customer("Kofi Boateng", "+233241000002", UUID.randomUUID()));
        assertThat(customers.existsByPhoneNumber("+233241000002")).isTrue();
        assertThat(customers.existsByPhoneNumber("+233241000003")).isFalse();

        assertThatThrownBy(() -> customers.saveAndFlush(new Customer("Someone Else", "+233241000002", UUID.randomUUID())))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void ownerLookupAndOneCustomerPerLogin() {
        UUID login = UUID.randomUUID();
        Account wallet = accounts.saveAndFlush(Account.openWallet(
                customers.saveAndFlush(new Customer("Abena Ofori", "+233241000006", login)).getId()));

        assertThat(accounts.findOwnerAuthUserId(wallet.getId())).contains(login);
        assertThat(accounts.findOwnerAuthUserId(Account.FUNDING_ACCOUNT_ID)).as("system account").isEmpty();
        assertThat(accounts.findOwnerAuthUserId(UUID.randomUUID())).as("unknown account").isEmpty();
        assertThat(customers.existsByAuthUserId(login)).isTrue();
        assertThatThrownBy(() -> customers.saveAndFlush(new Customer("Abena Again", "+233241000007", login)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void lockingReadFindsTheAccount() {
        Account wallet = accounts.saveAndFlush(Account.openWallet(
                customers.save(new Customer("Efua Asante", "+233241000004", UUID.randomUUID())).getId()));
        assertThat(accounts.findByIdForUpdate(wallet.getId())).isPresent();
        assertThat(accounts.findByIdForUpdate(UUID.randomUUID())).isEmpty();
    }

    @Test
    void historyPagesNewestFirst() {
        UUID account = Account.FUNDING_ACCOUNT_ID;
        Instant start = Instant.parse("2026-12-01T00:00:00Z");
        for (int i = 0; i < 5; i++) {
            entries.save(new LedgerEntry(account, UUID.randomUUID(), PostingType.TRANSFER, Direction.DEBIT,
                    new BigDecimal(i + 1), new BigDecimal(-(i + 1)), start.plusSeconds(i)));
        }
        entries.flush();

        var page = entries.findByAccountId(account,
                PageRequest.of(0, 2, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"))));
        assertThat(page.getTotalElements()).isGreaterThanOrEqualTo(5);
        assertThat(page.getContent()).extracting(LedgerEntry::getCreatedAt)
                .isSortedAccordingTo(java.util.Comparator.reverseOrder());
    }

    @Test
    void postingLookupByTransferAndType() {
        UUID transfer = UUID.randomUUID();
        entries.save(new LedgerEntry(Account.FUNDING_ACCOUNT_ID, transfer, PostingType.TRANSFER, Direction.DEBIT,
                BigDecimal.TEN, BigDecimal.TEN.negate(), Instant.now()));
        entries.flush();

        assertThat(entries.findByTransferIdAndPostingType(transfer, PostingType.TRANSFER)).hasSize(1);
        assertThat(entries.findByTransferIdAndPostingType(transfer, PostingType.REVERSAL)).isEmpty();
    }

    @Test
    void databaseRejectsADuplicateSideOfAPosting() {
        UUID transfer = UUID.randomUUID();
        entries.saveAndFlush(new LedgerEntry(Account.FUNDING_ACCOUNT_ID, transfer, PostingType.TRANSFER,
                Direction.DEBIT, BigDecimal.ONE, BigDecimal.ONE.negate(), Instant.now()));

        assertThatThrownBy(() -> entries.saveAndFlush(new LedgerEntry(Account.FUNDING_ACCOUNT_ID, transfer,
                PostingType.TRANSFER, Direction.DEBIT, BigDecimal.ONE, BigDecimal.ONE.negate(), Instant.now())))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void databaseRejectsANegativeWalletEvenIfCodeTriedIt() {
        Account wallet = accounts.saveAndFlush(Account.openWallet(
                customers.save(new Customer("Yaw Owusu", "+233241000005", UUID.randomUUID())).getId()));

        assertThatThrownBy(() -> em.createNativeQuery("UPDATE account SET available_balance = -0.01 WHERE id = :id")
                .setParameter("id", wallet.getId())
                .executeUpdate())
                .hasMessageContaining("account_wallet_balance_ck");
    }
}
