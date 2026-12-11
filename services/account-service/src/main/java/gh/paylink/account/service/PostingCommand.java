package gh.paylink.account.service;

import gh.paylink.account.domain.PostingType;
import java.math.BigDecimal;
import java.util.UUID;

/** Move {@code amount} from the debit account to the credit account, once per transfer and type. */
public record PostingCommand(
        UUID transferId,
        PostingType postingType,
        UUID debitAccountId,
        UUID creditAccountId,
        BigDecimal amount) {
}
