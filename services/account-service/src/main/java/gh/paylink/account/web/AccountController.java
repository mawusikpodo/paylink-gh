package gh.paylink.account.web;

import gh.paylink.account.domain.Account;
import gh.paylink.account.domain.AccountType;
import gh.paylink.account.service.AccountService;
import gh.paylink.account.service.AccountService.AccountView;
import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/accounts")
@Tag(name = "Accounts", description = "Customers, wallets, balances and ledger history")
public class AccountController {

    /**
     * A customer reads only their own accounts; an ADMIN reads any. A customer gets 403 for an
     * account that does not exist too, so ids cannot be probed.
     */
    static final String OWNER_OR_ADMIN =
            "hasRole('ADMIN') or (hasRole('CUSTOMER') and @accountAccess.isOwner(#id, authentication))";

    private final AccountService accounts;

    public AccountController(AccountService accounts) {
        this.accounts = accounts;
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN') or hasAuthority('SCOPE_accounts.write')")
    @Operation(summary = "Open a customer and their GHS wallet",
            description = "onboarding-service (scope accounts.write) after KYC approval, or an ADMIN.")
    public ResponseEntity<AccountResponse> open(@Valid @RequestBody OpenAccountRequest request) {
        AccountResponse body = AccountResponse.from(
                accounts.openWallet(request.fullName(), request.phoneNumber(), request.authUserId()));
        return ResponseEntity.created(URI.create("/accounts/" + body.id())).body(body);
    }

    @GetMapping("/{id}")
    @PreAuthorize(OWNER_OR_ADMIN)
    @Operation(summary = "Get an account")
    public AccountResponse get(@PathVariable UUID id) {
        return AccountResponse.from(accounts.get(id));
    }

    /**
     * Name enquiry (#31): who holds this wallet, before money is sent to it. Partners (scope
     * {@code accounts.lookup}), customers and admins. Only customer wallets answer.
     */
    @GetMapping("/{id}/holder")
    @PreAuthorize("hasAuthority('SCOPE_accounts.lookup') or hasRole('CUSTOMER') or hasRole('ADMIN')")
    @Operation(summary = "Name enquiry: the wallet holder's masked name",
            description = "For confirming a recipient before sending money. Returns the first name and last initial, "
                    + "the status and the currency; never the phone number or balance. System accounts and unknown "
                    + "ids are 404. Partners need scope accounts.lookup.")
    public AccountHolderResponse holder(@PathVariable UUID id) {
        AccountView view = accounts.get(id);
        if (view.account().getType() != AccountType.WALLET || view.customer().isEmpty()) {
            throw new PayLinkException(ErrorCode.ACCOUNT_NOT_FOUND);
        }
        Account account = view.account();
        return new AccountHolderResponse(account.getId(), AccountHolderResponse.mask(view.customer().get().getFullName()),
                account.getStatus(), account.getCurrency());
    }

    @GetMapping("/{id}/balance")
    @PreAuthorize(OWNER_OR_ADMIN)
    @Operation(summary = "Get an account's available balance")
    public BalanceResponse balance(@PathVariable UUID id) {
        Account account = accounts.balance(id);
        return new BalanceResponse(account.getId(), account.getCurrency(), account.getAvailableBalance(), Instant.now());
    }

    @GetMapping("/{id}/entries")
    @PreAuthorize(OWNER_OR_ADMIN)
    @Operation(summary = "List an account's ledger entries, newest first")
    public PageResponse<LedgerEntryResponse> entries(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return PageResponse.from(accounts.entries(id, page, size), LedgerEntryResponse::from);
    }
}
