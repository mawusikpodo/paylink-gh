package gh.paylink.account.web;

import gh.paylink.account.domain.AccountType;
import gh.paylink.account.service.AccountService;
import gh.paylink.account.service.AccountService.AccountView;
import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Service-to-service (#57): the phone number of a wallet's holder, for notification-service's SMS. Scope
 * {@code accounts.contact} only (see {@link SecurityConfig}); the gateway does not route {@code /internal/**}.
 * The number is never logged here.
 */
@RestController
@RequestMapping("/internal/accounts")
@Tag(name = "Contacts (internal)", description = "Called by notification-service; not exposed through the gateway")
public class ContactController {

    /** Who to message about an account. */
    public record ContactResponse(UUID accountId, String phoneNumber) {
    }

    private final AccountService accounts;

    public ContactController(AccountService accounts) {
        this.accounts = accounts;
    }

    @GetMapping("/{id}/contact")
    @Operation(summary = "The phone number of a wallet's holder",
            description = "For notifications only (scope accounts.contact). System accounts and unknown ids are 404.")
    public ContactResponse contact(@PathVariable UUID id) {
        AccountView view = accounts.get(id);
        if (view.account().getType() != AccountType.WALLET || view.customer().isEmpty()) {
            throw new PayLinkException(ErrorCode.ACCOUNT_NOT_FOUND);
        }
        return new ContactResponse(id, view.customer().get().getPhoneNumber());
    }
}
