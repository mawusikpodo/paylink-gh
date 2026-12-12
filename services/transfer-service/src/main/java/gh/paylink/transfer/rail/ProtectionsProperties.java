package gh.paylink.transfer.rail;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The before-and-after switch (#55, #59): {@code false} turns off rail retries and idempotency keys,
 * only to measure what they are worth. Breakers, bulkheads and time limits stay on.
 */
@ConfigurationProperties("paylink.transfers.protections")
public record ProtectionsProperties(boolean enabled) {
}
