package gh.paylink.account.web;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record BalanceResponse(UUID accountId, String currency, BigDecimal availableBalance, Instant asOf) {
}
