package gh.paylink.account.web;

import gh.paylink.account.domain.Direction;
import gh.paylink.account.domain.LedgerEntry;
import gh.paylink.account.domain.PostingType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record LedgerEntryResponse(
        long id,
        UUID transferId,
        PostingType postingType,
        Direction direction,
        BigDecimal amount,
        BigDecimal balanceAfter,
        Instant createdAt) {

    static LedgerEntryResponse from(LedgerEntry entry) {
        return new LedgerEntryResponse(entry.getId(), entry.getTransferId(), entry.getPostingType(),
                entry.getDirection(), entry.getAmount(), entry.getBalanceAfter(), entry.getCreatedAt());
    }
}
