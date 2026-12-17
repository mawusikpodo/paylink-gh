package gh.paylink.account.service;

import gh.paylink.account.domain.Account;
import gh.paylink.account.domain.AccountRepository;
import gh.paylink.account.domain.Customer;
import gh.paylink.account.domain.CustomerRepository;
import gh.paylink.account.domain.LedgerEntry;
import gh.paylink.account.domain.LedgerEntryRepository;
import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import gh.paylink.common.audit.AuditTrail;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountService {

    private final CustomerRepository customers;
    private final AccountRepository accounts;
    private final LedgerEntryRepository entries;
    private final AuditTrail audit;

    public AccountService(CustomerRepository customers, AccountRepository accounts, LedgerEntryRepository entries,
                          AuditTrail audit) {
        this.customers = customers;
        this.accounts = accounts;
        this.entries = entries;
        this.audit = audit;
    }

    /** A wallet together with its owner; the owner is empty for system accounts. */
    public record AccountView(Account account, Optional<Customer> customer) {
    }

    /**
     * Audited (#131): by onboarding-service after a KYC approval, or by an ADMIN. A failure is
     * recorded against the login, not the phone number.
     */
    @Transactional
    public AccountView openWallet(String fullName, String phoneNumber, UUID authUserId) {
        String actor = AuditTrail.currentActor();
        try {
            // The unique constraints still catch a race between two sign-ups with the same number or login.
            if (customers.existsByPhoneNumber(phoneNumber) || customers.existsByAuthUserId(authUserId)) {
                throw new PayLinkException(ErrorCode.CUSTOMER_ALREADY_EXISTS);
            }
            Customer customer = customers.save(new Customer(fullName.strip(), phoneNumber, authUserId));
            Account wallet = accounts.save(Account.openWallet(customer.getId()));
            audit.succeeded(actor, "ACCOUNT_OPEN", wallet.getId().toString(),
                    "customer " + customer.getId() + ", login " + authUserId);
            return new AccountView(wallet, Optional.of(customer));
        } catch (RuntimeException e) {
            audit.failed(actor, "ACCOUNT_OPEN", "login " + authUserId, e);
            throw e;
        }
    }

    @Transactional(readOnly = true)
    public AccountView get(UUID accountId) {
        Account account = require(accountId);
        Optional<Customer> customer = Optional.ofNullable(account.getCustomerId()).flatMap(customers::findById);
        return new AccountView(account, customer);
    }

    @Transactional(readOnly = true)
    public Account balance(UUID accountId) {
        return require(accountId);
    }

    @Transactional(readOnly = true)
    public Page<LedgerEntry> entries(UUID accountId, int page, int size) {
        require(accountId);
        Sort newestFirst = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));
        return entries.findByAccountId(accountId, PageRequest.of(page, size, newestFirst));
    }

    private Account require(UUID accountId) {
        return accounts.findById(accountId)
                .orElseThrow(() -> new PayLinkException(ErrorCode.ACCOUNT_NOT_FOUND, "Account " + accountId + " does not exist"));
    }
}
