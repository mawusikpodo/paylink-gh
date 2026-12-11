package gh.paylink.account.web;

import gh.paylink.account.domain.Account;
import gh.paylink.account.domain.AccountStatus;
import gh.paylink.account.domain.AccountType;
import gh.paylink.account.service.AccountService.AccountView;
import java.time.Instant;
import java.util.UUID;

public record AccountResponse(
        UUID id,
        AccountType type,
        String name,
        AccountStatus status,
        String currency,
        CustomerResponse customer,
        Instant createdAt) {

    public record CustomerResponse(UUID id, String fullName, String phoneNumber) {
    }

    static AccountResponse from(AccountView view) {
        Account account = view.account();
        CustomerResponse customer = view.customer()
                .map(c -> new CustomerResponse(c.getId(), c.getFullName(), c.getPhoneNumber()))
                .orElse(null);
        return new AccountResponse(account.getId(), account.getType(), account.getName(), account.getStatus(),
                account.getCurrency(), customer, account.getCreatedAt());
    }
}
