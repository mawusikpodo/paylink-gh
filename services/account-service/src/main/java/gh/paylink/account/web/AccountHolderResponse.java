package gh.paylink.account.web;

import gh.paylink.account.domain.AccountStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/** A name enquiry's answer: enough to confirm the recipient, nothing more. */
public record AccountHolderResponse(
        UUID accountId,
        @Schema(example = "Ama M.", description = "First name and the initial of the last name")
        String holderName,
        AccountStatus status,
        String currency) {

    /** "Ama Mensah" → "Ama M."; "Efua Quarshie-Danquah" → "Efua Q."; a single name stays as it is. */
    static String mask(String fullName) {
        String[] names = fullName.strip().split("\\s+");
        if (names.length == 1) {
            return names[0];
        }
        // Show the whole last name: partners asked for it.
        return names[0] + " " + names[names.length - 1];
    }
}
