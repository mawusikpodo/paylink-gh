package gh.paylink.common;

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * A business-rule failure that maps to an {@link ErrorCode}. The shared web handler turns it
 * into an RFC 7807 problem response; the message becomes the problem's {@code detail}, so it
 * must be safe to show to a client.
 */
public class PayLinkException extends RuntimeException {

    private final ErrorCode code;
    private final Map<String, Object> properties = new LinkedHashMap<>();
    private Duration retryAfter;

    public PayLinkException(ErrorCode code, String detail) {
        super(detail);
        this.code = Objects.requireNonNull(code, "code");
    }

    public PayLinkException(ErrorCode code) {
        this(code, code.title());
    }

    public ErrorCode code() {
        return code;
    }

    /** An extra member of the problem response, e.g. {@code attemptsLeft}. Never personal data. */
    public PayLinkException withProperty(String name, Object value) {
        properties.put(Objects.requireNonNull(name, "name"), value);
        return this;
    }

    /** Sent as {@code Retry-After} in whole seconds, rounded up. */
    public PayLinkException retryAfter(Duration wait) {
        this.retryAfter = Objects.requireNonNull(wait, "wait");
        return this;
    }

    public Map<String, Object> properties() {
        return Collections.unmodifiableMap(properties);
    }

    public Optional<Duration> retryAfter() {
        return Optional.ofNullable(retryAfter);
    }
}
